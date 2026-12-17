package org.edu_sharing.spring.security.server.oauth2.cimd;

import java.util.Map;

/**
 * The answer of a successful fetch.
 *
 * @param url          the url that was requested
 * @param body         the body as received
 * @param json         the body, parsed as JSON object
 * @param cacheControl the value of the {@code Cache-Control} header(s), null if the answer had none
 */
public record FetchedDocument(String url, String body, Map<String, Object> json, String cacheControl) {
}
