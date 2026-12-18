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
import org.edu_sharing.spring.security.server.oauth2.BearerTokenParser;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;

import java.io.IOException;
import java.text.ParseException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Keeps a call with a DPoP bound access token ({@code Authorization: DPoP}, EDUC-5) or with a bearer token for the REST API (F-004, F-008: a JWT whose
 * {@code aud} contains the REST audience, on {@code /rest/*}, {@code /graphql}, {@code /preview} or {@code /eduservlet/download}) away from the HTTP session of the caller: the rest of the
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

    /** Request attribute set for a request that got a request-local session because of a bearer token for the REST audience (F-008 AC-11). */
    public static final String REQUEST_LOCAL_ATTRIBUTE = JwtRequestLocalSessionFilter.class.getName() + ".REST_BEARER_REQUEST_LOCAL";

    private static final String REST_PATH = "/rest";
    private static final String GRAPHQL_PATH = "/graphql";
    private static final String PREVIEW_PATH = "/preview";
    private static final String DOWNLOAD_PATH = "/eduservlet/download";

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
     * Whether the request is a bearer call for the REST audience of this repository that gets a request-local session: {@code Authorization:
     * Bearer <jwt>} (F-008 AC-7) whose unverified {@code aud} contains the REST audience, on {@code /rest/*} (but not on a self-validated bearer
     * endpoint), {@code /graphql}, {@code /preview} or {@code /eduservlet/download} (F-008 AC-2, AC-10). Any parse failure means no.
     */
    public static boolean isRestBearerRequest(HttpServletRequest request) {
        return isRestBearerRequest(request, JwtRequestLocalSessionFilter::homeRestAudience);
    }

    static boolean isRestBearerRequest(HttpServletRequest request, Supplier<String> restAudience) {
        String token = BearerTokenParser.fromHeader(request.getHeader("Authorization"));
        return token != null && isRequestLocalPath(request) && isRestAudienceToken(token, restAudience);
    }

    /** Whether the unverified {@code aud} of the token contains the REST audience of the home repository. Any parse failure means no. */
    public static boolean isRestAudienceToken(String token) {
        return isRestAudienceToken(token, JwtRequestLocalSessionFilter::homeRestAudience);
    }

    static boolean isRestAudienceToken(String token, Supplier<String> restAudience) {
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

    /** Whether the filter marked the request as one with a request-local session for a bearer token for the REST audience (also through wrappers). */
    public static boolean isMarked(ServletRequest request) {
        return Boolean.TRUE.equals(request.getAttribute(REQUEST_LOCAL_ATTRIBUTE));
    }

    /**
     * The paths with a request-local session for a bearer token for the REST audience, decided from the decoded, normalised path of the servlet
     * container ({@code getServletPath} plus {@code getPathInfo}, F-008 AC-10), not from the raw request URI: {@code /rest/*} except the
     * self-validated bearer endpoints, {@code /graphql} (no path info), {@code /preview} and {@code /eduservlet/download}.
     */
    private static boolean isRequestLocalPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        String pathInfo = request.getPathInfo();
        if (servletPath == null) {
            return false;
        }
        if (servletPath.equals(GRAPHQL_PATH)) {
            return true;
        }
        if (servletPath.equals(REST_PATH)) {
            return !ApiAuthenticationFilter.isSelfValidatedBearerEndpoint(pathInfo);
        }
        String path = servletPath + (pathInfo == null ? "" : pathInfo);
        return path.equals(PREVIEW_PATH) || path.equals(DOWNLOAD_PATH);
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (!(req instanceof HttpServletRequest http)) {
            chain.doFilter(req, res);
            return;
        }
        boolean restBearer = isRestBearerRequest(http, restAudience);
        if (!(DelegatedAccessAuthenticator.isDPoPRequest(http) || restBearer)) {
            chain.doFilter(req, res);
            return;
        }
        RequestLocalSessionRequest wrapped = new RequestLocalSessionRequest(http);
        if (restBearer) {
            wrapped.setAttribute(REQUEST_LOCAL_ATTRIBUTE, Boolean.TRUE);
        }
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
