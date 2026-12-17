package org.edu_sharing.spring.security.server.oauth2;

import com.nimbusds.jwt.JWTParser;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.text.ParseException;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
public class OAuth2TokenService {

    private final OAuth2ConfigService oAuth2ConfigService;
    private final TrustedIssuerRegistry trustedIssuerRegistry;
    private final ObjectProvider<RegisteredClientRepository> registeredClientRepository;

    /**
     * The context path of this repository. The issuer of the authorization server of Spring ({@link OAuth2AuthorizationServerConfig} sets no
     * fixed issuer) is derived from the request as scheme://host[:port] + context path, so the path of the issuer of our own tokens is this one.
     * It is also the prefix of the jwks url in {@link #newOwnDecoder()}.
     */
    static final String OWN_ISSUER_PATH = "/edu-sharing";

    /**
     * An authenticated bearer token: the verified token and the edu-sharing user it stands for.
     *
     * @param own whether the token was issued by the authorization server of this repository (as opposed to a trusted issuer)
     */
    public record AuthenticatedToken(Jwt jwt, String username, boolean own) {
        public AuthenticatedToken(Jwt jwt, String username) {
            this(jwt, username, false);
        }
    }

    private volatile JwtDecoder ownDecoder;
    private volatile boolean ownDecoderResolved;

    public OAuth2TokenService(OAuth2ConfigService oAuth2ConfigService, TrustedIssuerRegistry trustedIssuerRegistry,
                              ObjectProvider<RegisteredClientRepository> registeredClientRepository) {
        log.info("Initializing OAuth2TokenService");
        this.oAuth2ConfigService = oAuth2ConfigService;
        this.trustedIssuerRegistry = trustedIssuerRegistry;
        this.registeredClientRepository = registeredClientRepository;
    }

    /**
     * Validates a bearer token and returns the edu-sharing user it authenticates.
     * <p>
     * The token is routed to a decoder by its iss claim: issuers listed in
     * {@code security.authentication.oauth2.trustedIssuers} are decoded with their own key set, everything
     * else is held against the key set of the authorization server of this repository. The issuer of our
     * own tokens is derived from the request url (no fixed issuer is configured in
     * {@link OAuth2AuthorizationServerConfig}), so it cannot be matched against a fixed string: an own token is
     * accepted only if its issuer is a url whose host is a trusted host of the home application and whose path is
     * {@link #OWN_ISSUER_PATH}, and if its audience is the REST API or a client without {@code resources} that is registered here (see {@link #ownAudienceValidator()}). A token of any other
     * issuer is rejected.
     * <p>
     * An issuer may be configured several times, once per client that is allowed to call us. The decoded
     * token is then matched against those entries by audience / authorizedParty, and the user mapping of
     * the matching entry is applied.
     *
     * @return the verified token with the user name, or null if the token could not be verified
     */
    public AuthenticatedToken extractUsername(String token) {
        String issuer = readIssuerUnverified(token);
        if (issuer == null) {
            return null;
        }

        TrustedIssuerRegistry.TrustedIssuerGroup group = trustedIssuerRegistry.get(issuer);
        if (group != null) {
            // the claims of the parse above are unverified and must only be used for routing - from
            // here on everything is read off the validated token
            Jwt jwt = decode(group.getDecoder(), token, issuer, "trusted issuer " + issuer);
            if (jwt == null) {
                return null;
            }
            TrustedIssuerRegistry.TrustedIssuerContext context = group.match(jwt);
            if (context == null) {
                // match() logged which entries the token was held against
                return null;
            }
            String username = context.resolveUsername(jwt);
            if (username == null) {
                log.warn("token of trusted issuer {} is valid but carries no user name claim", issuer);
                return null;
            }
            return new AuthenticatedToken(jwt, username);
        }

        JwtDecoder own = getOwnDecoder();
        if (own == null) {
            log.warn("got a bearer token of issuer {} but neither is that issuer trusted nor is the "
                    + "authorization server of this repository enabled", issuer);
            return null;
        }
        Jwt jwt = decode(own, token, issuer, "the local authorization server");
        return jwt == null ? null : new AuthenticatedToken(jwt, jwt.getSubject(), true);
    }

    /**
     * reads the iss claim without verifying the token, used to pick the decoder
     */
    private String readIssuerUnverified(String token) {
        try {
            return JWTParser.parse(token).getJWTClaimsSet().getIssuer();
        } catch (ParseException e) {
            log.warn("bearer token is not a readable jwt: {}", e.getMessage());
            return null;
        }
    }

    /**
     * @param keySet what the token was verified against, named in the log so that a token failing
     *               against the wrong key set is not mistaken for a broken signature
     */
    private Jwt decode(JwtDecoder decoder, String token, String issuer, String keySet) {
        try {
            return decoder.decode(token);
        } catch (JwtValidationException e) {
            // claim level rejections: expired, wrong issuer, wrong audience, wrong authorized party
            log.warn("rejected bearer token of issuer {}: {}", issuer,
                    e.getErrors().stream().map(OAuth2Error::getDescription).collect(Collectors.joining("; ")));
        } catch (JwtException e) {
            // signature, malformed token or the key set could not be retrieved
            log.warn("could not verify bearer token of issuer {} against the key set of {}: {}",
                    issuer, keySet, e.getMessage());
        }
        return null;
    }

    /**
     * The decoder for tokens issued by this repository, or null when the authorization server is disabled.
     * Built once instead of per call - each build sets up its own key set cache, so building it per request
     * means one http request to our own jwks endpoint for every api call.
     */
    private JwtDecoder getOwnDecoder() {
        if (!ownDecoderResolved) {
            synchronized (this) {
                if (!ownDecoderResolved) {
                    if (oAuth2ConfigService.getDefaultConfig().isEnabled()) {
                        NimbusJwtDecoder decoder = newOwnDecoder();
                        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                                JwtValidators.createDefault(), ownIssuerValidator(), ownAudienceValidator()));
                        ownDecoder = decoder;
                    } else {
                        log.info("authorization server is disabled, only tokens of trusted issuers are accepted");
                    }
                    ownDecoderResolved = true;
                }
            }
        }
        return ownDecoder;
    }

    /** The decoder (key set) for our own tokens; a method of its own so that a test can bring its own key. */
    NimbusJwtDecoder newOwnDecoder() {
        return NimbusJwtDecoder
                .withJwkSetUri(homeRepository().getBaseUrl() + OWN_ISSUER_PATH + "/oauth2server/jwks")
                .build();
    }

    ApplicationInfo homeRepository() {
        return ApplicationInfoList.getHomeRepository();
    }

    /**
     * The issuer of an own token must be a http(s) url whose host is a trusted host of the home application and whose path is
     * {@link #OWN_ISSUER_PATH}.
     */
    OAuth2TokenValidator<Jwt> ownIssuerValidator() {
        return jwt -> {
            String issuer = jwt.getClaimAsString("iss");
            if (isOwnIssuer(issuer)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                    "the issuer " + issuer + " is not a trusted host with the path " + OWN_ISSUER_PATH, null));
        };
    }

    private boolean isOwnIssuer(String issuer) {
        if (StringUtils.isBlank(issuer)) {
            return false;
        }
        try {
            URI uri = new URI(issuer);
            // Note: isTrustedHost also accepts "*" and internal IPs (needed for debugging/dev); a stricter check is still to be decided (EDUC-4).
            return ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                    && uri.getHost() != null
                    && homeRepository().isTrustedHost(uri.getHost())
                    && OWN_ISSUER_PATH.equals(uri.getPath());
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * The audience of an own token must contain the audience of the REST API ({@code <base-url>/edu-sharing/rest}) or the client id of a client
     * of this repository that has no {@code resources} (legacy, F-001). A token for a resource of a client, or with the client id of a client with
     * {@code resources}, is not for the REST API.
     */
    OAuth2TokenValidator<Jwt> ownAudienceValidator() {
        return jwt -> {
            List<String> audience = jwt.getAudience();
            String restAudience = ResourceBinding.restAudience(homeRepository());
            if (audience != null && restAudience != null && audience.contains(restAudience)) {
                return OAuth2TokenValidatorResult.success();
            }
            RegisteredClientRepository available = registeredClientRepository.getIfAvailable();
            // F-005 AC-48: the static clients only, a lookup in a further source (Client ID Metadata Documents) would be an outbound
            // request caused by an unauthenticated REST call
            RegisteredClientRepository clients = available instanceof ClientSources sources ? sources.staticClients() : available;
            if (clients != null && audience != null && audience.stream().anyMatch(a -> isClientWithoutResources(clients, a))) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                    "the audience " + audience + " is neither the REST API nor a client registered in this repository without resources", null));
        };
    }

    /** Only the clients of the configuration are consulted (F-005 AC-48), see {@link ClientSources#staticClients()}. */
    private static boolean isClientWithoutResources(RegisteredClientRepository clients, String clientId) {
        RegisteredClient client = clients.findByClientId(clientId);
        return client != null && ResourceBinding.resources(client).isEmpty();
    }

    public String getAccessToken(HttpServletRequest request) {

        String accessToken = request.getParameter(CCConstants.REQUEST_PARAM_ACCESSTOKEN);
        if(accessToken != null && !accessToken.trim().isEmpty()) return accessToken;

        String authHdr = request.getHeader("Authorization");
        if (authHdr != null) {
            if (authHdr.length() > 6 && authHdr.substring(0, 6).equalsIgnoreCase("Bearer")) {
                return authHdr.substring(6).trim();
            }
        }
        return null;
    }
}
