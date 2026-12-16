package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.MappingMatch;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata;
import org.springframework.security.oauth2.server.authorization.http.converter.OAuth2AuthorizationServerMetadataHttpMessageConverter;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.web.OAuth2AuthorizationServerMetadataEndpointFilter;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The metadata of the authorization server as a client sees it behind the frontend-server: the real
 * {@link AuthorizationServerSettings} of {@link OAuth2AuthorizationServerConfig}, the context filter of Spring
 * (which resolves the issuer from the request) and the metadata endpoint filter. The scheme of the request is
 * what the external Tomcat connector sets, the host is the forwarded {@code Host} header.
 */
class AuthorizationServerMetadataTest {

    private static final String CONTEXT_PATH = "/edu-sharing";
    private static final String METADATA_PATH = CONTEXT_PATH + "/.well-known/oauth-authorization-server";
    private static final String ISSUER = "https://repository.example.org/edu-sharing";

    @Test
    @DisplayName("F-003 AC-13 issuer is the public origin plus context path")
    void issuerIsThePublicOriginPlusContextPath() throws Exception {
        // Arrange
        HttpServletRequest request = request("https", "repository.example.org", 443);

        // Act
        OAuth2AuthorizationServerMetadata metadata = fetchMetadata(request);

        // Assert
        assertEquals(ISSUER, metadata.getIssuer().toString());
    }

    @Test
    @DisplayName("F-003 AC-14 endpoints are below the issuer")
    void endpointsAreBelowTheIssuer() throws Exception {
        // Arrange
        HttpServletRequest request = request("https", "repository.example.org", 443);

        // Act
        OAuth2AuthorizationServerMetadata metadata = fetchMetadata(request);

        // Assert
        assertEquals(ISSUER + "/oauth2server/authorize", metadata.getAuthorizationEndpoint().toString());
        assertEquals(ISSUER + "/oauth2server/token", metadata.getTokenEndpoint().toString());
        assertEquals(ISSUER + "/oauth2server/jwks", metadata.getJwkSetUrl().toString());
    }

    /** a request as the repository sees it: the path below the context path, the scheme of the connector, the forwarded host */
    private static HttpServletRequest request(String scheme, String host, int port) {
        Map<String, Object> attributes = new HashMap<>();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("GET");
        when(request.getScheme()).thenReturn(scheme);
        when(request.getServerName()).thenReturn(host);
        when(request.getServerPort()).thenReturn(port);
        when(request.getContextPath()).thenReturn(CONTEXT_PATH);
        when(request.getRequestURI()).thenReturn(METADATA_PATH);
        // the default servlet: the whole path below the context path is path info of no servlet prefix
        HttpServletMapping mapping = mock(HttpServletMapping.class);
        when(mapping.getMappingMatch()).thenReturn(MappingMatch.DEFAULT);
        when(request.getHttpServletMapping()).thenReturn(mapping);
        when(request.getServletPath()).thenReturn("");
        when(request.getPathInfo()).thenReturn(METADATA_PATH.substring(CONTEXT_PATH.length()));
        when(request.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.<String>getArgument(0)));
        doAnswer(invocation -> attributes.put(invocation.getArgument(0), invocation.getArgument(1)))
                .when(request).setAttribute(anyString(), any());
        return request;
    }

    /** runs the request through the context filter and the metadata endpoint filter and reads what was written */
    private static OAuth2AuthorizationServerMetadata fetchMetadata(HttpServletRequest request) throws Exception {
        AuthorizationServerSettings settings = new OAuth2AuthorizationServerConfig().authorizationServerSettings();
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

        Filter metadataFilter = new OAuth2AuthorizationServerMetadataEndpointFilter();
        FilterChain notFound = (req, res) -> {
            throw new AssertionError("the metadata endpoint filter did not answer the request");
        };
        // the context filter is package private in spring, and the endpoint filter needs the context it sets
        authorizationServerContextFilter(settings).doFilter(request, response,
                (req, res) -> metadataFilter.doFilter(req, res, notFound));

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

    private static Filter authorizationServerContextFilter(AuthorizationServerSettings settings) throws Exception {
        Class<?> type = Class.forName("org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.AuthorizationServerContextFilter");
        Constructor<?> constructor = type.getDeclaredConstructor(AuthorizationServerSettings.class);
        constructor.setAccessible(true);
        return (Filter) constructor.newInstance(settings);
    }
}
