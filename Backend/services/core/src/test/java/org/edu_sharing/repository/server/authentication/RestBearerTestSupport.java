package org.edu_sharing.repository.server.authentication;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.security.server.oauth2.delegated.JwtRequestLocalSessionFilter;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.security.oauth2.jwt.Jwt;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Synthetic requests, tokens and responses for the tests of the filters that handle a bearer token for the REST audience (F-008). */
final class RestBearerTestSupport {

    static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";

    private RestBearerTestSupport() {
    }

    static String jwt(String... audience) {
        return new PlainJWT(new JWTClaimsSet.Builder().subject("alice").audience(List.of(audience)).build()).serialize();
    }

    static Jwt verified(Map<String, Object> claims) {
        Jwt.Builder builder = Jwt.withTokenValue("synthetic").header("alg", "none").subject("alice")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        claims.forEach(builder::claim);
        return builder.build();
    }

    static MockedStatic<ApplicationInfoList> homeRepository() {
        ApplicationInfo home = mock(ApplicationInfo.class);
        when(home.getClientBaseUrl()).thenReturn("https://repo.example.org/edu-sharing");
        when(home.getAppId()).thenReturn("repo-app-1");
        MockedStatic<ApplicationInfoList> list = Mockito.mockStatic(ApplicationInfoList.class);
        list.when(ApplicationInfoList::getHomeRepository).thenReturn(home);
        return list;
    }

    /**
     * A request for a servlet path. A request that carries a token for the REST audience in the header is marked as request-local when {@code
     * marked} is set (what the JwtRequestLocalSessionFilter does for /preview and /eduservlet/download).
     */
    static HttpServletRequest request(String method, String servletPath, String queryString, String authorization, boolean marked) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn(method);
        when(request.getContextPath()).thenReturn("/edu-sharing");
        when(request.getServletPath()).thenReturn(servletPath);
        when(request.getRequestURI()).thenReturn("/edu-sharing" + servletPath);
        when(request.getRequestURL()).thenReturn(new StringBuffer("https://repo.example.org/edu-sharing" + servletPath));
        when(request.getQueryString()).thenReturn(queryString);
        when(request.getHeader("Authorization")).thenReturn(authorization);
        Map<String, Object> attributes = new HashMap<>();
        if (marked) {
            attributes.put(JwtRequestLocalSessionFilter.REQUEST_LOCAL_ATTRIBUTE, Boolean.TRUE);
        }
        when(request.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.getArgument(0)));
        return request;
    }

    /** A response that records status and headers. */
    static final class Response {
        final HttpServletResponse mock = mock(HttpServletResponse.class);
        final Map<String, String> headers = new HashMap<>();
        final AtomicInteger status = new AtomicInteger(200);
        final StringWriter body = new StringWriter();

        Response() {
            try {
                when(mock.getWriter()).thenReturn(new PrintWriter(body));
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
            doAnswer(invocation -> {
                headers.put(invocation.getArgument(0), invocation.getArgument(1));
                return null;
            }).when(mock).setHeader(anyString(), anyString());
            doAnswer(invocation -> {
                status.set(invocation.getArgument(0));
                return null;
            }).when(mock).setStatus(anyInt());
        }
    }
}
