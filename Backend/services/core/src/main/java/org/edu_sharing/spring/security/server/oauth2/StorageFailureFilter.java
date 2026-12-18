package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2StorageException;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Answers a storage failure of the authorization server (F-008 AC-20 to AC-26, AC-54). The storage services raise an
 * {@link OAuth2StorageException}, which is no {@code AuthenticationException}, so no endpoint filter of Spring answers it and no other
 * authentication provider is tried. The filter sits in front of all endpoint filters of the chain and translates it by endpoint:
 * <ul>
 *   <li>token and device authorization endpoint: 500 with the JSON body {@code error=server_error} (AC-21, AC-22, AC-26), no token;</li>
 *   <li>revocation and introspection endpoint: 503 (AC-23, AC-54), never {@code active=false};</li>
 *   <li>authorization endpoint (also when the consent is stored), device verification and the consent pages: 500 with the error page of F-005
 *       without details (AC-24, AC-25), no redirect and no code.</li>
 * </ul>
 * The failure was logged by the storage service; nothing of it is in the response and it is not logged again.
 */
@Slf4j
public final class StorageFailureFilter extends OncePerRequestFilter {

    private static final RequestMatcher JSON_SERVER_ERROR = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/token"),
            PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/device_authorization_endpoint"));
    private static final RequestMatcher UNAVAILABLE = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/revoke"),
            PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/introspect"));

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (ServletException | RuntimeException e) {
            if (!isStorageFailure(e) || response.isCommitted()) {
                throw e;
            }
            answer(request, response);
        }
    }

    private static boolean isStorageFailure(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause() == current ? null : current.getCause()) {
            if (current instanceof OAuth2StorageException) {
                return true;
            }
        }
        return false;
    }

    private static void answer(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.resetBuffer();
        if (JSON_SERVER_ERROR.matches(request)) {
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            response.setContentType("application/json;charset=UTF-8");
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("Pragma", "no-cache");
            response.getOutputStream().write("{\"error\":\"server_error\"}".getBytes(StandardCharsets.UTF_8));
        } else if (UNAVAILABLE.matches(request)) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader("Cache-Control", "no-store");
        } else {
            AuthorizationResponseHandlers.sendErrorPage(response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
    }
}
