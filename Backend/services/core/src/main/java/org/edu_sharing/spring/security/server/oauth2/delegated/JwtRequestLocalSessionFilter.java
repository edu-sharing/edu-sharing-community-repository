package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jwt.JWTParser;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.restservices.ApiAuthenticationFilter;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;

import java.io.IOException;
import java.text.ParseException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Keeps a call with a DPoP bound access token ({@code Authorization: DPoP}, EDUC-5) or with a bearer token for the REST API (F-004: a JWT whose
 * {@code aud} contains the REST audience, on {@code /rest/*} or {@code /graphql}) away from the HTTP session of the caller: the rest of the
 * chain gets a request with a session that lives for this request only ({@link RequestLocalSessionRequest}). When the request is done the ticket
 * that was created for it is ended and the session is invalidated; a session the caller sent along (JSESSIONID) is neither read nor changed.
 * <p>
 * For a bearer token only the unverified {@code aud} claim decides; the token itself is verified later by the {@code ApiAuthenticationFilter}.
 * <p>
 * Must be mapped before every filter that may touch the session, i.e. before the Spring security chain and the context management filter. Any
 * other request passes unchanged.
 */
@Slf4j
public class JwtRequestLocalSessionFilter implements Filter {

    private static final String BEARER = "Bearer";
    private static final String REST_PATH = "/rest";
    private static final String GRAPHQL_PATH = "/graphql";

    private final Consumer<String> ticketEnd;
    private final Supplier<String> restAudience;

    public JwtRequestLocalSessionFilter() {
        this(ticket -> AuthenticationToolAPI.getInstance().logoutWithoutSecurityContext(ticket), JwtRequestLocalSessionFilter::homeRestAudience);
    }

    /** @param ticketEnd ends a ticket of the repository */
    JwtRequestLocalSessionFilter(Consumer<String> ticketEnd) {
        this(ticketEnd, JwtRequestLocalSessionFilter::homeRestAudience);
    }

    /**
     * @param ticketEnd    ends a ticket of the repository
     * @param restAudience the REST audience of the home repository, null if unknown
     */
    public JwtRequestLocalSessionFilter(Consumer<String> ticketEnd, Supplier<String> restAudience) {
        this.ticketEnd = ticketEnd;
        this.restAudience = restAudience;
    }

    private static String homeRestAudience() {
        return ResourceBinding.restAudience(ApplicationInfoList.getHomeRepository());
    }

    /**
     * Whether the request is a bearer call for the REST API of this repository, i.e. gets a request-local session: {@code Authorization:
     * Bearer <jwt>} (scheme case-insensitive) whose unverified {@code aud} contains the REST audience, on {@code /rest/*} (but not on a
     * self-validated bearer endpoint) or {@code /graphql}. Any parse failure means no.
     */
    public static boolean isRestBearerRequest(HttpServletRequest request) {
        return isRestBearerRequest(request, JwtRequestLocalSessionFilter::homeRestAudience);
    }

    static boolean isRestBearerRequest(HttpServletRequest request, Supplier<String> restAudience) {
        String token = bearerToken(request.getHeader("Authorization"));
        if (token == null || !isRestOrGraphqlPath(request)) {
            return false;
        }
        List<String> audience;
        try {
            audience = JWTParser.parse(token).getJWTClaimsSet().getAudience();
        } catch (ParseException | RuntimeException e) {
            return false;
        }
        if (audience == null || audience.isEmpty()) {
            return false;
        }
        String rest = restAudience.get();
        return rest != null && audience.contains(rest);
    }

    /** The token of an {@code Authorization: Bearer <token>} header; null for any other header. */
    static String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.length() <= BEARER.length() + 1
                || !authorizationHeader.regionMatches(true, 0, BEARER, 0, BEARER.length())
                || !Character.isWhitespace(authorizationHeader.charAt(BEARER.length()))) {
            return null;
        }
        String token = authorizationHeader.substring(BEARER.length()).trim();
        return token.isEmpty() ? null : token;
    }

    /** {@code /rest/*} except the self-validated bearer endpoints, and {@code /graphql}, relative to the context path. */
    private static boolean isRestOrGraphqlPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) {
            return false;
        }
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && uri.startsWith(context)) {
            uri = uri.substring(context.length());
        }
        int parameters = uri.indexOf(';');
        if (parameters >= 0) {
            uri = uri.substring(0, parameters);
        }
        if (uri.equals(GRAPHQL_PATH) || uri.startsWith(GRAPHQL_PATH + "/")) {
            return true;
        }
        if (!uri.startsWith(REST_PATH + "/")) {
            return false;
        }
        return !ApiAuthenticationFilter.isSelfValidatedBearerEndpoint(uri.substring(REST_PATH.length()));
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (!(req instanceof HttpServletRequest http)
                || !(DelegatedAccessAuthenticator.isDPoPRequest(http) || isRestBearerRequest(http, restAudience))) {
            chain.doFilter(req, res);
            return;
        }
        RequestLocalSessionRequest wrapped = new RequestLocalSessionRequest(http);
        try {
            chain.doFilter(wrapped, res);
        } finally {
            String ticket = wrapped.ticket();
            log.debug("request local session of user {} for {}", wrapped.username(), http.getRequestURI());
            wrapped.endSession();
            if (StringUtils.isNotBlank(ticket)) {
                try {
                    ticketEnd.accept(ticket);
                } catch (RuntimeException e) {
                    log.warn("could not end the ticket of a request with a request local session: {}", e.getMessage(), e);
                }
            }
        }
    }
}
