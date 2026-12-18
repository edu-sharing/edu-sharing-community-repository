package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import org.edu_sharing.repository.client.tools.CCConstants;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * The one place that reads an access token off a request (F-008 AC-5, AC-7): the bearer scheme of the {@code Authorization} header and the
 * {@code accessToken} query parameter.
 */
public final class BearerTokenParser {

    private static final String SCHEME = "Bearer";

    private BearerTokenParser() {
    }

    /** Whether the header starts with the bearer scheme name (case-insensitive), well formed or not. */
    public static boolean startsWithBearer(String authorizationHeader) {
        return authorizationHeader != null && authorizationHeader.regionMatches(true, 0, SCHEME, 0, SCHEME.length());
    }

    /**
     * The token of an {@code Authorization: Bearer <token>} header: the scheme (case-insensitive), one or more spaces (RFC 9110 {@code 1*SP}) and a
     * non-empty token without whitespace. Null for any other header, also for a malformed bearer header.
     */
    public static String fromHeader(String authorizationHeader) {
        if (!startsWithBearer(authorizationHeader)) {
            return null;
        }
        int start = SCHEME.length();
        while (start < authorizationHeader.length() && authorizationHeader.charAt(start) == ' ') {
            start++;
        }
        if (start == SCHEME.length() || start == authorizationHeader.length()) {
            return null;
        }
        String token = authorizationHeader.substring(start);
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return null;
            }
        }
        return token;
    }

    /** A header that starts with the bearer scheme name but is not of the form of {@link #fromHeader(String)}. */
    public static boolean isMalformedHeader(String authorizationHeader) {
        return startsWithBearer(authorizationHeader) && fromHeader(authorizationHeader) == null;
    }

    /**
     * The first {@code accessToken} parameter of the query string; a form body is never read. Null if there is none, an empty string for an
     * empty or undecodable value.
     */
    public static String fromQuery(HttpServletRequest request) {
        String query = request.getQueryString();
        if (query == null || query.isEmpty()) {
            return null;
        }
        for (String pair : query.split("&", -1)) {
            int equals = pair.indexOf('=');
            String name = equals < 0 ? pair : pair.substring(0, equals);
            if (!CCConstants.REQUEST_PARAM_ACCESSTOKEN.equals(decode(name))) {
                continue;
            }
            return equals < 0 ? "" : decode(pair.substring(equals + 1));
        }
        return null;
    }

    /** The token of a request as {@code OAuth2TokenService#getAccessToken} reads it: a non-blank query parameter, otherwise the bearer header. */
    public static String fromRequest(HttpServletRequest request) {
        String parameter = fromQuery(request);
        if (parameter != null && !parameter.isBlank()) {
            return parameter;
        }
        return fromHeader(request.getHeader("Authorization"));
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
