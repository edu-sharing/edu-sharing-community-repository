package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.http.converter.OAuth2ErrorHttpMessageConverter;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;

/**
 * Answers a request to a machine endpoint of the authorization server (token, introspection, revocation) that carries no usable client
 * authentication, as RFC 6749 section 5.2 describes it: HTTP 401, {@code application/json} and {@code {"error":"invalid_client"}}, together with
 * a {@code WWW-Authenticate} header. Without it the security filter chain answers 401 with an empty body before any provider runs (F-002 AC-21).
 */
final class ClientAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String REALM = "edu-sharing-oauth2server";

    private final OAuth2ErrorHttpMessageConverter errorConverter = new OAuth2ErrorHttpMessageConverter();

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) throws IOException {
        OAuth2Error error = new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT, "client authentication is required", null);
        response.setHeader("WWW-Authenticate", "Basic realm=\"" + REALM + "\"");
        ServletServerHttpResponse httpResponse = new ServletServerHttpResponse(response);
        httpResponse.setStatusCode(HttpStatus.UNAUTHORIZED);
        errorConverter.write(error, MediaType.APPLICATION_JSON, httpResponse);
    }
}
