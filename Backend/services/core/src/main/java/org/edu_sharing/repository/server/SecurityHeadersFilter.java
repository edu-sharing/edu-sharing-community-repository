package org.edu_sharing.repository.server;

import com.typesafe.config.Config;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.HttpMethod;
import lombok.SneakyThrows;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;

import java.io.IOException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;

public class SecurityHeadersFilter implements Filter {

    /**
     * the nonce of the request that is currently handled by this thread.
     * It is only valid while the request is running, {@link #getOrCreateNonce(HttpServletRequest)} is the
     * authoritative source and stores it at the request itself.
     */
    public static ThreadLocal<String> ngCspNonce = new ThreadLocal<>();

    private static final String REQUEST_ATTRIBUTE_NONCE = SecurityHeadersFilter.class.getName() + ".nonce";

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        Filter.super.init(filterConfig);
    }

    @SneakyThrows
    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse, FilterChain filterChain) throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest)servletRequest;
        HttpServletResponse res = (HttpServletResponse)servletResponse;

        getOrCreateNonce(req);

        try {
            if (HttpMethod.GET.equals(req.getMethod())) {
                addResponseHeaders(res);
            }
            filterChain.doFilter(servletRequest, servletResponse);
        } finally {
            // the thread is pooled, a leftover nonce must never be reused by the next request
            ngCspNonce.remove();
        }
    }

    /**
     * the nonce of the given request, generated on first access.
     * It is bound to the request (not only to the thread), so that all consumers of a request - the csp header
     * itself as well as every inline tag that is rendered later on - use the very same value.
     */
    @SneakyThrows
    public static String getOrCreateNonce(HttpServletRequest req) {
        String nonce = (String) req.getAttribute(REQUEST_ATTRIBUTE_NONCE);
        if (nonce == null) {
            nonce = generateNonceHash();
            req.setAttribute(REQUEST_ATTRIBUTE_NONCE, nonce);
        }
        ngCspNonce.set(nonce);
        return nonce;
    }

    /**
     * generate a - for this request - unique nonce hash that can/will be used to secure the angular injected style tags
     */
    private static String generateNonceHash() throws NoSuchAlgorithmException {
        SecureRandom instance = SecureRandom.getInstance("SHA1PRNG");
        byte[] nonce = new byte[16];
        instance.nextBytes(nonce);
        return Base64.getEncoder().encodeToString(nonce);
    }

    private void addResponseHeaders(HttpServletResponse resp) {
        getConfiguredHeaders().entrySet().forEach(h -> resp.setHeader(h.getKey(), h.getValue()));
    }

    /**
     * csp headers that are built from a config object of directives.
     * The report only variant is not sent by default and is meant to try out a stricter policy:
     * violations are reported to the browser console (and to a report-uri/report-to, if configured)
     * without breaking the page.
     */
    private static final List<String> CSP_HEADERS = List.of(
            "Content-Security-Policy",
            "Content-Security-Policy-Report-Only"
    );

    public static Map<String,String> getConfiguredHeaders(){
        Config headers = LightbendConfigLoader.get().getConfig("angular.headers");
        Map<String, String> headerList = new java.util.HashMap<>(Map.of("X-XSS-Protection", headers.getString("X-XSS-Protection"),
                "X-Frame-Options", headers.getString("X-Frame-Options")));
        for(String cspHeader: CSP_HEADERS) {
            if (headers.hasPath(cspHeader)) {
                headerList.put(cspHeader, buildCsp(headers.getConfig(cspHeader)));
            }
        }
        for(String entry: List.of("Referrer-Policy")) {
            if (headers.hasPath(entry) && headers.getString(entry) != null) {
                headerList.put(entry, headers.getString(entry));
            }
        }
        return headerList;
    }

    private static String buildCsp(Config securityConfigs) {
        StringBuilder joined = new StringBuilder();
        String ngCspNonceVal = ngCspNonce.get() == null ? "" : ngCspNonce.get();
        securityConfigs.entrySet().forEach((e) ->
                joined.append(e.getKey()).append(" ").append(
                        e.getValue().unwrapped().toString().replace("{{ngCspNonce}}", ngCspNonceVal)
                ).append("; ")
        );
        return joined.toString();
    }

    @Override
    public void destroy() {
        Filter.super.destroy();
    }

}
