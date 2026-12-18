package org.edu_sharing.spring.security.server.oauth2.cimd;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.MappingMatch;
import org.edu_sharing.spring.security.basic.EduSharingPrincipal;
import org.edu_sharing.spring.security.server.oauth2.AuthorizationResponseHandlers;
import org.edu_sharing.spring.security.server.oauth2.RedirectUriPatternValidator;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.web.OAuth2AuthorizationEndpointFilter;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AuthorizationCodeRequestAuthenticationConverter;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AuthorizationConsentAuthenticationConverter;
import org.springframework.security.web.authentication.DelegatingAuthenticationConverter;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The authorization endpoint as {@link org.edu_sharing.spring.security.server.oauth2.OAuth2AuthorizationServerConfig} builds it: Spring's filter
 * with the providers, the redirect uri validator, the converters and the response handlers of the repository, on the flow fixture. The user is
 * authenticated; requests and responses are hand made (services/core has no spring-test).
 */
final class AuthorizationEndpointHarness {

    static final String CONTEXT_PATH = "/edu-sharing";
    static final String PATH = "/oauth2server/authorize";

    /** What the endpoint did with a request. */
    record Result(String redirect, int status, String contentType, String body, boolean passedOn) {

        /** The query parameters of the redirect. */
        Map<String, String> redirectParameters() {
            Map<String, String> parameters = new LinkedHashMap<>();
            String query = java.net.URI.create(redirect).getRawQuery();
            if (query != null) {
                for (String pair : query.split("&")) {
                    String[] keyValue = pair.split("=", 2);
                    parameters.put(keyValue[0], java.net.URLDecoder.decode(keyValue.length > 1 ? keyValue[1] : "", StandardCharsets.UTF_8));
                }
            }
            return parameters;
        }
    }

    final CimdFlowFixture fixture;
    final InMemoryOAuth2AuthorizationConsentService consents = new InMemoryOAuth2AuthorizationConsentService();
    final OAuth2AuthorizationEndpointFilter filter;
    /** A filter in front of the endpoint filter (F-008 AC-24), or null. */
    jakarta.servlet.Filter outer;

    AuthorizationEndpointHarness(CimdFlowFixture fixture) {
        this.fixture = fixture;
        OAuth2AuthorizationCodeRequestAuthenticationProvider codeProvider =
                new OAuth2AuthorizationCodeRequestAuthenticationProvider(fixture.sources, fixture.authorizations, consents);
        codeProvider.setAuthenticationValidator(RedirectUriPatternValidator.authorizationEndpointValidator());
        OAuth2AuthorizationConsentAuthenticationProvider consentProvider =
                new OAuth2AuthorizationConsentAuthenticationProvider(fixture.sources, fixture.authorizations, consents);
        filter = new OAuth2AuthorizationEndpointFilter(new ProviderManager(codeProvider, consentProvider), PATH);
        filter.setAuthenticationConverter(new DelegatingAuthenticationConverter(List.of(
                new ClientIdMetadataAuthorizationRequestConverter(new OAuth2AuthorizationCodeRequestAuthenticationConverter(), fixture.sources, fixture.clock),
                new ClientIdMetadataAuthorizationRequestConverter(new OAuth2AuthorizationConsentAuthenticationConverter(), fixture.sources, fixture.clock))));
        filter.setAuthenticationSuccessHandler(AuthorizationResponseHandlers.success());
        filter.setAuthenticationFailureHandler(AuthorizationResponseHandlers.error());
        filter.setConsentPage("/rest/authentication/v1/oauth2consent");
    }

    /** The parameters of a valid authorization request of the client of the fixture. */
    static Map<String, String> validRequest() {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("response_type", "code");
        parameters.put("client_id", CimdFlowFixture.CLIENT_ID);
        parameters.put("redirect_uri", CimdFlowFixture.CALLBACK);
        parameters.put("scope", "mcp");
        parameters.put("state", "xyz");
        parameters.put("code_challenge", CimdFlowFixture.challenge(CimdFlowFixture.VERIFIER));
        parameters.put("code_challenge_method", "S256");
        parameters.put("resource", CimdFlowFixture.RESOURCE);
        return parameters;
    }

    Result get(Map<String, String> parameters) {
        return run("GET", parameters);
    }

    Result post(Map<String, String> parameters) {
        return run("POST", parameters);
    }

    private Result run(String method, Map<String, String> parameters) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new EduSharingPrincipal(CimdFlowFixture.USER, List.of(), null, (java.io.Serializable) null), null, List.of()));
        try {
            AtomicReference<String> redirect = new AtomicReference<>();
            AtomicReference<Integer> status = new AtomicReference<>(200);
            AtomicReference<String> contentType = new AtomicReference<>();
            StringWriter body = new StringWriter();
            AtomicBoolean passedOn = new AtomicBoolean();
            HttpServletResponse response = mock(HttpServletResponse.class);
            doAnswer(invocation -> {
                redirect.set(invocation.getArgument(0));
                status.set(302);
                return null;
            }).when(response).sendRedirect(anyString());
            when(response.encodeRedirectURL(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
            doAnswer(invocation -> {
                status.set(invocation.getArgument(0));
                return null;
            }).when(response).setStatus(anyInt());
            doAnswer(invocation -> {
                status.set(invocation.getArgument(0));
                return null;
            }).when(response).sendError(anyInt(), any());
            doAnswer(invocation -> {
                contentType.set(invocation.getArgument(0));
                return null;
            }).when(response).setContentType(anyString());
            when(response.getWriter()).thenReturn(new PrintWriter(body));
            FilterChain chain = (req, res) -> passedOn.set(true);
            if (outer == null) {
                filter.doFilter(request(method, parameters), response, chain);
            } else {
                outer.doFilter(request(method, parameters), response, (rq, rs) -> filter.doFilter(rq, rs, chain));
            }
            return new Result(redirect.get(), status.get(), contentType.get(), body.toString(), passedOn.get());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static HttpServletRequest request(String method, Map<String, String> parameters) {
        Map<String, Object> attributes = new HashMap<>();
        Map<String, String[]> parameterMap = new LinkedHashMap<>();
        parameters.forEach((key, value) -> parameterMap.put(key, new String[]{value}));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getScheme()).thenReturn("https");
        when(request.getServerName()).thenReturn("repo.example.org");
        when(request.getServerPort()).thenReturn(443);
        when(request.getContextPath()).thenReturn(CONTEXT_PATH);
        when(request.getRequestURI()).thenReturn(CONTEXT_PATH + PATH);
        when(request.getRequestURL()).thenAnswer(invocation -> new StringBuffer("https://repo.example.org" + CONTEXT_PATH + PATH));
        HttpServletMapping mapping = mock(HttpServletMapping.class);
        when(mapping.getMappingMatch()).thenReturn(MappingMatch.DEFAULT);
        when(request.getHttpServletMapping()).thenReturn(mapping);
        when(request.getServletPath()).thenReturn("");
        when(request.getPathInfo()).thenReturn(PATH);
        // Spring tells query from form parameters by the query string
        when(request.getQueryString()).thenReturn(method.equals("GET") ? parameters.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&")) : null);
        when(request.getParameterMap()).thenReturn(parameterMap);
        when(request.getParameter(anyString())).thenAnswer(invocation -> {
            String[] values = parameterMap.get(invocation.<String>getArgument(0));
            return values == null ? null : values[0];
        });
        when(request.getParameterValues(anyString())).thenAnswer(invocation -> parameterMap.get(invocation.<String>getArgument(0)));
        when(request.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.<String>getArgument(0)));
        doAnswer(invocation -> attributes.put(invocation.getArgument(0), invocation.getArgument(1))).when(request).setAttribute(anyString(), any());
        return request;
    }
}
