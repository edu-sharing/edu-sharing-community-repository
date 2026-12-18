package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletMapping;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.MappingMatch;

import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Runs an action of an endpoint behind the {@link StorageFailureFilter} of the authorization server chain and records the answer, for the tests of
 * the storage failures (F-008 AC-21 to AC-26, AC-54). Requests and responses are hand made (services/core has no spring-test).
 */
public final class StorageFailureProbe {

    public static final String CONTEXT_PATH = "/edu-sharing";

    /** An action that needs the storage and fails with an exception. */
    public interface Action {
        void run() throws Exception;
    }

    /** What the filter answered. */
    public record Answer(int status, String contentType, Map<String, String> headers, String body, boolean redirected, boolean passedOn) {
    }

    private StorageFailureProbe() {
    }

    /** Runs the action as the endpoint with the given path (below the servlet context, e.g. {@code /oauth2server/token}). */
    public static Answer run(String path, Action action) {
        try {
            Map<String, String> headers = new HashMap<>();
            int[] status = {200};
            String[] contentType = {null};
            boolean[] redirected = {false};
            boolean[] passedOn = {false};
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            StringWriter text = new StringWriter();
            HttpServletResponse response = mock(HttpServletResponse.class);
            doAnswer(invocation -> {
                status[0] = invocation.getArgument(0);
                return null;
            }).when(response).setStatus(anyInt());
            doAnswer(invocation -> {
                contentType[0] = invocation.getArgument(0);
                return null;
            }).when(response).setContentType(anyString());
            doAnswer(invocation -> headers.put(invocation.getArgument(0), invocation.getArgument(1))).when(response).setHeader(anyString(), anyString());
            doAnswer(invocation -> {
                redirected[0] = true;
                return null;
            }).when(response).sendRedirect(anyString());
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
                    bytes.write(b);
                }
            });
            when(response.getWriter()).thenReturn(new PrintWriter(text));
            FilterChain chain = (request, res) -> {
                passedOn[0] = true;
                try {
                    action.run();
                } catch (RuntimeException | jakarta.servlet.ServletException | java.io.IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            new StorageFailureFilter().doFilter(request(path), response, chain);
            return new Answer(status[0], contentType[0], headers, bytes.toString(StandardCharsets.UTF_8) + text, redirected[0], passedOn[0]);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A request for the path; the mapping of the dispatcher servlet, like the other hand made requests of the tests of the authorization server. */
    public static HttpServletRequest request(String path) {
        Map<String, Object> attributes = new HashMap<>();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("POST");
        when(request.getScheme()).thenReturn("https");
        when(request.getServerName()).thenReturn("repo.example.org");
        when(request.getServerPort()).thenReturn(443);
        when(request.getContextPath()).thenReturn(CONTEXT_PATH);
        when(request.getRequestURI()).thenReturn(CONTEXT_PATH + path);
        when(request.getRequestURL()).thenAnswer(invocation -> new StringBuffer("https://repo.example.org" + CONTEXT_PATH + path));
        HttpServletMapping mapping = mock(HttpServletMapping.class);
        when(mapping.getMappingMatch()).thenReturn(MappingMatch.DEFAULT);
        when(request.getHttpServletMapping()).thenReturn(mapping);
        when(request.getServletPath()).thenReturn("");
        when(request.getPathInfo()).thenReturn(path);
        when(request.getAttribute(anyString())).thenAnswer(invocation -> attributes.get(invocation.<String>getArgument(0)));
        doAnswer(invocation -> attributes.put(invocation.getArgument(0), invocation.getArgument(1))).when(request).setAttribute(anyString(), any());
        return request;
    }
}
