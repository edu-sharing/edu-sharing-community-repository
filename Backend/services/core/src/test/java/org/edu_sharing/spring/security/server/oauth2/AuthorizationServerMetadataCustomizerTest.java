package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.MappingMatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.http.converter.OAuth2AuthorizationServerMetadataHttpMessageConverter;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.web.OAuth2AuthorizationServerMetadataEndpointFilter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The metadata of the authorization server with the customizer of the repository, through Spring's metadata endpoint filter. */
class AuthorizationServerMetadataCustomizerTest {

    private static final String CONTEXT_PATH = "/edu-sharing";
    private static final String PATH = "/.well-known/oauth-authorization-server";
    private static final String ISSUER = "https://repository.example.org/edu-sharing";

    @AfterEach
    void tearDown() {
        AuthorizationServerContextHolder.resetContext();
    }

    @Test
    @DisplayName("F-005 AC-37 announces iss support")
    void announcesIssSupport() throws Exception {
        // Arrange
        AuthorizationServerMetadataCustomizer withoutFeature = new AuthorizationServerMetadataCustomizer(() -> false);
        AuthorizationServerMetadataCustomizer withFeature = new AuthorizationServerMetadataCustomizer(() -> true);

        // Act
        OAuth2AuthorizationServerMetadata off = fetchMetadata(withoutFeature);
        OAuth2AuthorizationServerMetadata on = fetchMetadata(withFeature);

        // Assert
        assertEquals(Boolean.TRUE, off.getClaims().get("authorization_response_iss_parameter_supported"), "also when the feature is off");
        assertEquals(Boolean.TRUE, on.getClaims().get("authorization_response_iss_parameter_supported"));
        assertEquals(ISSUER, off.getIssuer().toString(), "the rest of the metadata is Spring's");
    }

    @Test
    @DisplayName("F-005 AC-56 announces CIMD only with a non-empty list and none with it or a static public client")
    void announcesCimdAndNoneOnlyWithANonEmptyList() throws Exception {
        // Arrange
        AuthorizationServerMetadataCustomizer empty = new AuthorizationServerMetadataCustomizer(() -> false);
        AuthorizationServerMetadataCustomizer listed = new AuthorizationServerMetadataCustomizer(() -> true);

        // Act
        OAuth2AuthorizationServerMetadata off = fetchMetadata(empty);
        OAuth2AuthorizationServerMetadata on = fetchMetadata(listed);

        // Assert
        assertNull(off.getClaims().get("client_id_metadata_document_supported"));
        assertFalse(off.getTokenEndpointAuthenticationMethods().contains("none"));
        assertEquals(Boolean.TRUE, on.getClaims().get("client_id_metadata_document_supported"));
        assertTrue(on.getTokenEndpointAuthenticationMethods().contains("none"));
        List<String> expected = off.getTokenEndpointAuthenticationMethods();
        assertTrue(on.getTokenEndpointAuthenticationMethods().containsAll(expected), "the other methods stay");
        assertEquals(expected.size() + 1, on.getTokenEndpointAuthenticationMethods().size());
    }

    private static OAuth2AuthorizationServerMetadata fetchMetadata(AuthorizationServerMetadataCustomizer customizer) throws Exception {
        AuthorizationServerSettings settings = new OAuth2AuthorizationServerConfig().authorizationServerSettings();
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return ISSUER;
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return settings;
            }
        });
        Map<String, Object> attributes = new HashMap<>();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("GET");
        when(request.getScheme()).thenReturn("https");
        when(request.getServerName()).thenReturn("repository.example.org");
        when(request.getServerPort()).thenReturn(443);
        when(request.getContextPath()).thenReturn(CONTEXT_PATH);
        when(request.getRequestURI()).thenReturn(CONTEXT_PATH + PATH);
        HttpServletMapping mapping = mock(HttpServletMapping.class);
        when(mapping.getMappingMatch()).thenReturn(MappingMatch.DEFAULT);
        when(request.getHttpServletMapping()).thenReturn(mapping);
        when(request.getServletPath()).thenReturn("");
        when(request.getPathInfo()).thenReturn(PATH);
        when(request.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.<String>getArgument(0)));
        doAnswer(invocation -> attributes.put(invocation.getArgument(0), invocation.getArgument(1))).when(request).setAttribute(anyString(), any());

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getOutputStream()).thenReturn(new ServletOutputStream() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener writeListener) {
            }

            @Override
            public void write(int b) {
                body.write(b);
            }
        });
        OAuth2AuthorizationServerMetadataEndpointFilter filter = new OAuth2AuthorizationServerMetadataEndpointFilter();
        filter.setAuthorizationServerMetadataCustomizer(customizer);
        FilterChain notFound = (req, res) -> {
            throw new AssertionError("the metadata endpoint filter did not answer the request");
        };
        filter.doFilter(request, response, notFound);

        HttpInputMessage message = new HttpInputMessage() {
            @Override
            public InputStream getBody() throws IOException {
                return new ByteArrayInputStream(body.toByteArray());
            }

            @Override
            public HttpHeaders getHeaders() {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_JSON);
                return headers;
            }
        };
        return new OAuth2AuthorizationServerMetadataHttpMessageConverter().read(OAuth2AuthorizationServerMetadata.class, message);
    }
}
