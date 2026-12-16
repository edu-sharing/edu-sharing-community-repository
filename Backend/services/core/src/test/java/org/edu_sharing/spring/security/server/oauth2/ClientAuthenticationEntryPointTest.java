package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.MappingMatch;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ClientAuthenticationEntryPointTest {

    private final ByteArrayOutputStream body = new ByteArrayOutputStream();

    private HttpServletRequest request(String path) {
        HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getRequestURI()).thenReturn(path);
        when(request.getServletPath()).thenReturn(path);
        when(request.getContextPath()).thenReturn("");
        HttpServletMapping mapping = Mockito.mock(HttpServletMapping.class);
        when(mapping.getMappingMatch()).thenReturn(MappingMatch.DEFAULT);
        when(request.getHttpServletMapping()).thenReturn(mapping);
        return request;
    }

    private HttpServletResponse response() throws IOException {
        HttpServletResponse response = Mockito.mock(HttpServletResponse.class);
        when(response.getOutputStream()).thenReturn(new ServletOutputStream() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {
            }

            @Override
            public void write(int b) {
                body.write(b);
            }
        });
        return response;
    }

    private String json() {
        return body.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("F-002 AC-21 the entry point answers 401 with a json invalid_client error")
    void theEntryPointAnswers401WithAJsonInvalidClientError() throws Exception {
        // Arrange
        HttpServletResponse response = response();

        // Act
        new ClientAuthenticationEntryPoint().commence(request("/oauth2server/token"), response, new InsufficientAuthenticationException("x"));

        // Assert
        verify(response).setStatus(401);
        verify(response).setHeader("Content-Type", "application/json");
        verify(response).setHeader("WWW-Authenticate", "Basic realm=\"" + ClientAuthenticationEntryPoint.REALM + "\"");
        assertTrue(json().contains("\"error\":\"invalid_client\""), json());
    }

    @Test
    @DisplayName("F-002 AC-21 a token, introspection or revocation request without client authentication gets invalid_client")
    void aMachineEndpointRequestWithoutClientAuthenticationGetsInvalidClient() throws Exception {
        for (String path : new String[]{"/oauth2server/token", "/oauth2server/introspect", "/oauth2server/revoke"}) {
            // Arrange
            body.reset();
            HttpServletResponse response = response();
            AuthenticationEntryPoint login = Mockito.mock(AuthenticationEntryPoint.class);

            // Act
            OAuth2AuthorizationServerConfig.entryPoint(login).commence(request(path), response, new InsufficientAuthenticationException("x"));

            // Assert
            verify(response).setStatus(401);
            assertTrue(json().contains("\"error\":\"invalid_client\""), path + ": " + json());
            Mockito.verifyNoInteractions(login);
        }
    }

    @Test
    @DisplayName("the authorize endpoint keeps its redirect to the login page and other endpoints keep the empty 401")
    void theAuthorizeEndpointKeepsItsLoginRedirectAndOthersTheEmpty401() throws Exception {
        // Arrange
        AuthenticationEntryPoint login = Mockito.mock(AuthenticationEntryPoint.class);
        HttpServletRequest authorize = request("/oauth2server/authorize");
        HttpServletResponse authorizeResponse = response();
        HttpServletResponse otherResponse = response();

        // Act
        AuthenticationEntryPoint underTest = OAuth2AuthorizationServerConfig.entryPoint(login);
        underTest.commence(authorize, authorizeResponse, new InsufficientAuthenticationException("x"));
        underTest.commence(request("/oauth2server/jwks"), otherResponse, new InsufficientAuthenticationException("x"));

        // Assert
        verify(login).commence(any(), any(), any());
        ArgumentCaptor<Integer> status = ArgumentCaptor.forClass(Integer.class);
        verify(otherResponse).setStatus(status.capture());
        assertEquals(401, status.getValue());
        assertEquals("", json());
        Mockito.verify(authorizeResponse, Mockito.never()).setStatus(anyInt());
    }
}
