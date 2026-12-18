package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * The answers of the authorization endpoint to the user agent, the ones of Spring Authorization Server 7.0.0 plus the issuer identifier of
 * RFC 9207 (F-005 AC-34 to AC-36): every redirect to the client - the code, and every error, whether Spring or the repository raised it -
 * carries {@code iss}, the issuer of the authorization server, for every client. The issuer is the one of the request context, the same
 * the metadata shows. Spring 7.0.0 has no hook to add a parameter, so the two handlers of the endpoint are replaced; they do what Spring's do
 * otherwise, with one difference: a request that cannot be redirected (unknown client, unusable redirect uri) is answered with a fixed HTML
 * page (HTTP 400) that does not name the reason (F-005 AC-27, AC-31).
 */
@Slf4j
public final class AuthorizationResponseHandlers {

    /** RFC 9207 */
    public static final String ISS = "iss";

    /** The page of a request that must not be redirected; the same for every reason, so that it tells nothing about the clients. */
    static final String ERROR_PAGE = "<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"UTF-8\"><title>Authorization request invalid</title></head>"
            + "<body><h1>Authorization request invalid</h1>"
            + "<p>The application that sent you here could not be identified or its request is not valid. "
            + "Please go back to the application and try again.</p></body></html>";

    private static final RedirectStrategy REDIRECT = new DefaultRedirectStrategy();

    private AuthorizationResponseHandlers() {
    }

    /** The redirect with the authorization code, {@code state} and {@code iss}. */
    public static AuthenticationSuccessHandler success() {
        return AuthorizationResponseHandlers::sendAuthorizationResponse;
    }

    /** The redirect with the error, {@code state} and {@code iss}; the error page if there is nowhere to redirect to. */
    public static AuthenticationFailureHandler error() {
        return AuthorizationResponseHandlers::sendErrorResponse;
    }

    private static void sendAuthorizationResponse(HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        OAuth2AuthorizationCodeRequestAuthenticationToken token = (OAuth2AuthorizationCodeRequestAuthenticationToken) authentication;
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(token.getRedirectUri())
                .queryParam(OAuth2ParameterNames.CODE, token.getAuthorizationCode().getTokenValue());
        addStateAndIssuer(uri, token.getState());
        REDIRECT.sendRedirect(request, response, uri.build(true).toUriString());
    }

    private static void sendErrorResponse(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        OAuth2AuthorizationCodeRequestAuthenticationToken token = null;
        OAuth2Error error = null;
        if (exception instanceof OAuth2AuthorizationCodeRequestAuthenticationException codeException) {
            token = codeException.getAuthorizationCodeRequestAuthentication();
            error = codeException.getError();
        }
        if (token == null || !StringUtils.hasText(token.getRedirectUri())) {
            // never redirect to a uri that was not checked: it would make the server an open redirector
            log.info("an authorization request is answered with the error page: {}", error);
            sendErrorPage(response, HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(token.getRedirectUri())
                .queryParam(OAuth2ParameterNames.ERROR, error.getErrorCode());
        if (StringUtils.hasText(error.getDescription())) {
            uri.queryParam(OAuth2ParameterNames.ERROR_DESCRIPTION, UriUtils.encode(error.getDescription(), StandardCharsets.UTF_8));
        }
        if (StringUtils.hasText(error.getUri())) {
            uri.queryParam(OAuth2ParameterNames.ERROR_URI, UriUtils.encode(error.getUri(), StandardCharsets.UTF_8));
        }
        addStateAndIssuer(uri, token.getState());
        REDIRECT.sendRedirect(request, response, uri.build(true).toUriString());
    }

    private static void addStateAndIssuer(UriComponentsBuilder uri, String state) {
        if (StringUtils.hasText(state)) {
            uri.queryParam(OAuth2ParameterNames.STATE, UriUtils.encode(state, StandardCharsets.UTF_8));
        }
        AuthorizationServerContext context = AuthorizationServerContextHolder.getContext();
        String issuer = context == null ? null : context.getIssuer();
        if (StringUtils.hasText(issuer)) {
            uri.queryParam(ISS, UriUtils.encode(issuer, StandardCharsets.UTF_8));
        } else {
            log.warn("the issuer of the authorization server is not known, the authorization response has no iss");
        }
    }

    /** The page with the given status; the same body for every reason (also F-008 AC-24, AC-25: a storage failure answers it with 500). */
    static void sendErrorPage(HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(ERROR_PAGE);
    }
}
