package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.TrackingApplicationInfo;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.authentication.ContextManagementFilter;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The part of the delegated, key-bound access of a connector (EDUC-5) that is shared by the filters of the resource side
 * ({@code ApiAuthenticationFilter} for {@code /rest} and {@code /graphql}, {@code AuthenticationFilter} for {@code /eduservlet}, and
 * {@code AuthenticationFilterPreview}):
 * <ul>
 *   <li>{@link #handleDPoPRequest}: a call with {@code Authorization: DPoP <token>}: token, proof (including the nonce), the restriction of
 *       {@link DelegatedAccessPolicy}, then authentication of the user for the duration of this request only;</li>
 *   <li>{@link #rejectIfDelegated}: a token that is bound to a key or restricted must not be presented as Bearer or via the {@code accesstoken}
 *       parameter.</li>
 * </ul>
 * Every response to a DPoP call carries the current {@code DPoP-Nonce}, set before the chain runs.
 */
@Slf4j
public class DelegatedAccessAuthenticator {

    public static final String SCHEME = "DPoP";
    public static final String HEADER_PROOF = "DPoP";
    public static final String HEADER_NONCE = "DPoP-Nonce";
    public static final String CLAIM_NODE = "node";
    public static final String CLAIM_ACTIONS = "actions";
    /** Session attribute (of the session of the request) with the node the access is restricted to. */
    public static final String SESSION_ATTRIBUTE_NODE = "edu-sharing.delegated.node";
    /** Session attribute (of the session of the request) with the actions the access is restricted to. */
    public static final String SESSION_ATTRIBUTE_ACTIONS = "edu-sharing.delegated.actions";


    private final OAuth2TokenService tokenService;
    private final DPoPProofValidator proofValidator;
    private final Supplier<ApplicationInfo> homeRepository;
    private final Supplier<AuthenticationToolAPI> authenticationTool;
    private final Function<String, ApplicationInfo> applicationById;

    public DelegatedAccessAuthenticator(OAuth2TokenService tokenService, DPoPProofValidator proofValidator,
                                        Supplier<ApplicationInfo> homeRepository, Supplier<AuthenticationToolAPI> authenticationTool) {
        this(tokenService, proofValidator, homeRepository, authenticationTool, ApplicationInfoList::getRepositoryInfoById);
    }

    public DelegatedAccessAuthenticator(OAuth2TokenService tokenService, DPoPProofValidator proofValidator,
                                        Supplier<ApplicationInfo> homeRepository, Supplier<AuthenticationToolAPI> authenticationTool,
                                        Function<String, ApplicationInfo> applicationById) {
        this.applicationById = applicationById;
        this.tokenService = tokenService;
        this.proofValidator = proofValidator;
        this.homeRepository = homeRepository;
        this.authenticationTool = authenticationTool;
    }

    /** Whether the request names the {@code DPoP} authorization scheme. */
    public static boolean isDPoPRequest(HttpServletRequest request) {
        return dPoPToken(request.getHeader("Authorization")) != null;
    }

    /** The token of an {@code Authorization: DPoP <token>} header; null for any other header. */
    static String dPoPToken(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.length() <= SCHEME.length() + 1
                || !authorizationHeader.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
                || !Character.isWhitespace(authorizationHeader.charAt(SCHEME.length()))) {
            return null;
        }
        String token = authorizationHeader.substring(SCHEME.length()).trim();
        return token.isEmpty() ? null : token;
    }

    /**
     * Whether the token is bound to a key ({@code cnf.jkt}) or restricted ({@code node}, {@code actions}). Only a token of this repository is: a
     * trusted foreign issuer decides on its own claims.
     */
    public static boolean isDelegated(OAuth2TokenService.AuthenticatedToken token) {
        return token != null && token.own() && (jkt(token.jwt()) != null || token.jwt().hasClaim(CLAIM_NODE) || token.jwt().hasClaim(CLAIM_ACTIONS));
    }

    private static String jkt(Jwt jwt) {
        Map<String, Object> cnf = jwt.getClaimAsMap("cnf");
        return cnf != null && cnf.get("jkt") instanceof String jkt && !jkt.isBlank() ? jkt : null;
    }

    /**
     * Refuses a token that must only be used with its proof when it arrives without one (Bearer, {@code accesstoken} parameter).
     *
     * @param status the status of the refusal: 401 for the api, 403 where a token like this is not used at all (preview)
     * @return true if the token is delegated and the response is written: the caller must stop
     */
    public boolean rejectIfDelegated(OAuth2TokenService.AuthenticatedToken token, HttpServletResponse response, int status) throws IOException {
        if (!isDelegated(token)) {
            return false;
        }
        log.warn("a DPoP bound or restricted access token was presented without its proof");
        response.setStatus(status);
        response.setHeader("WWW-Authenticate", SCHEME + " error=\"invalid_token\", error_description=\"the token must be used with the DPoP scheme\"");
        response.flushBuffer();
        return true;
    }

    /**
     * Handles a call with {@code Authorization: DPoP}.
     *
     * @return true if the call is authenticated and allowed, the request continues; false if the response has been written
     */
    public boolean handleDPoPRequest(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // before anything else, so that no answer loses it
        response.setHeader(HEADER_NONCE, proofValidator.currentNonce());
        response.addHeader("Access-Control-Expose-Headers", HEADER_NONCE + ", WWW-Authenticate");

        RequestLocalSessionRequest local = WebUtils.getNativeRequest(request, RequestLocalSessionRequest.class);
        if (local == null) {
            // the session of the caller would be used: refuse rather than authenticate into it
            log.error("a DPoP request reached the filter without a request local session, check the order of the filters (JwtRequestLocalSessionFilter)");
            return unauthorized(response, "invalid_token", "the request cannot be handled", HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }

        OAuth2TokenService.AuthenticatedToken token = tokenService.extractUsername(dPoPToken(request.getHeader("Authorization")));
        if (token == null || StringUtils.isBlank(token.username())) {
            return unauthorized(response, "invalid_token", "the access token could not be verified");
        }
        String jkt = token.own() ? jkt(token.jwt()) : null;
        if (jkt == null) {
            return unauthorized(response, "invalid_token", "the access token is not bound to a key");
        }
        List<String> proofs = Collections.list(request.getHeaders(HEADER_PROOF));
        if (proofs.size() != 1) {
            return unauthorized(response, DPoPProofException.INVALID_DPOP_PROOF, "exactly one DPoP header is required");
        }
        try {
            proofValidator.validate(proofs.get(0), request.getMethod(), request.getRequestURI(), dPoPToken(request.getHeader("Authorization")), true, jkt);
        } catch (DPoPProofException e) {
            if (DPoPProofException.USE_DPOP_NONCE.equals(e.getError())) {
                // the regular nonce handshake of RFC 9449: the client retries with the nonce of the response
                log.debug("DPoP proof without a current nonce, asking for the nonce: {}", e.getMessage());
            } else {
                log.info("DPoP proof rejected: {}", e.getMessage());
            }
            return unauthorized(response, e.getError(), e.getMessage());
        }

        if (isRestricted(token.jwt()) && !isAllowed(request, token.jwt())) {
            log.warn("a restricted access token was used outside of what it covers: {} {}", request.getMethod(), request.getRequestURI());
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.flushBuffer();
            return false;
        }

        try {
            HttpSession session = request.getSession(true);
            AuthenticationToolAPI authTool = authenticationTool.get();
            authTool.authenticateUser(token.username(), session, CCConstants.AUTH_TYPE_OAUTH);
            if (token.jwt().hasClaim(CLAIM_NODE)) {
                session.setAttribute(SESSION_ATTRIBUTE_NODE, token.jwt().getClaimAsString(CLAIM_NODE));
            }
            if (token.jwt().hasClaim(CLAIM_ACTIONS)) {
                session.setAttribute(SESSION_ATTRIBUTE_ACTIONS, token.jwt().getClaimAsStringList(CLAIM_ACTIONS));
            }
            if (authTool.validateAuthentication(session) == null) {
                return unauthorized(response, "invalid_token", "the user of the access token could not be authenticated");
            }
            markConnectorAccess(token);
        } catch (RuntimeException e) {
            log.error("could not authenticate the user of a DPoP access token: {}", e.getMessage(), e);
            return unauthorized(response, "invalid_token", "the user of the access token could not be authenticated");
        }
        return true;
    }

    /**
     * Makes the connector the token was issued to known as the accessing tool of this request, like a signed connector request
     * ({@code ContextManagementFilter#handleAppSignature}) does: the connector may deliver the content of the node it is restricted to.
     * Runs after {@code ContextManagementFilter} has reset the value for the request and is cleared by it when the request ends. Nothing is set
     * if the client of the token is not a registered application of type CONNECTOR, or if a verified application is already set.
     */
    private void markConnectorAccess(OAuth2TokenService.AuthenticatedToken token) {
        if (ContextManagementFilter.accessTool.get() != null) {
            return;
        }
        String clientId = clientId(token.jwt());
        ApplicationInfo app = clientId == null ? null : applicationById.apply(clientId);
        if (app != null && ApplicationInfo.TYPE_CONNECTOR.equals(app.getType())) {
            ContextManagementFilter.accessTool.set(new TrackingApplicationInfo(app, token.username()));
        }
    }

    /** The client the token was issued to: its id is the app id of the connector. */
    private static String clientId(Jwt jwt) {
        String clientId = jwt.getClaimAsString("azp");
        if (StringUtils.isBlank(clientId)) {
            clientId = jwt.getClaimAsString("client_id");
        }
        if (StringUtils.isBlank(clientId) && jwt.getAudience() != null && jwt.getAudience().size() == 1) {
            clientId = jwt.getAudience().get(0);
        }
        return StringUtils.isBlank(clientId) ? null : clientId;
    }

    private static boolean isRestricted(Jwt jwt) {
        return jwt.hasClaim(CLAIM_NODE) || jwt.hasClaim(CLAIM_ACTIONS);
    }

    private boolean isAllowed(HttpServletRequest request, Jwt jwt) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (path == null || (!contextPath.isEmpty() && !path.startsWith(contextPath + "/"))) {
            return false;
        }
        path = path.substring(contextPath.length());
        Map<String, List<String>> query = DelegatedAccessPolicy.parseQuery(request.getQueryString());
        List<String> actions = jwt.getClaimAsStringList(CLAIM_ACTIONS);
        return new DelegatedAccessPolicy(homeRepository.get().getAppId())
                .isAllowed(request.getMethod(), path, query, jwt.getClaimAsString(CLAIM_NODE), actions == null ? List.of() : actions);
    }

    private static boolean unauthorized(HttpServletResponse response, String error, String description) throws IOException {
        return unauthorized(response, error, description, HttpServletResponse.SC_UNAUTHORIZED);
    }

    private static boolean unauthorized(HttpServletResponse response, String error, String description, int status) throws IOException {
        response.setStatus(status);
        response.setHeader("WWW-Authenticate", SCHEME + " error=\"" + error + "\", error_description=\"" + description.replace('"', '\'') + "\"");
        response.flushBuffer();
        return false;
    }
}
