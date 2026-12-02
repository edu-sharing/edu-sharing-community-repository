package org.edu_sharing.spring.security.basic;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.edu_sharing.repository.server.SecurityHeadersFilter;
import org.springframework.security.web.header.HeaderWriter;

/**
 * writes the headers configured in "angular.headers" for every single request.
 * It must not be replaced by a StaticHeadersWriter: the csp contains a per request nonce
 * ({{ngCspNonce}}) which would otherwise be resolved once at startup - with an empty value.
 */
public class ConfiguredHeadersWriter implements HeaderWriter {

    @Override
    public void writeHeaders(HttpServletRequest request, HttpServletResponse response) {
        // the nonce may already have been created by the SecurityHeadersFilter, in that case it is reused
        SecurityHeadersFilter.getOrCreateNonce(request);
        SecurityHeadersFilter.getConfiguredHeaders().forEach(response::setHeader);
    }
}
