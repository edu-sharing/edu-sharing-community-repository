package org.edu_sharing.spring.security.server.oauth2.delegated;

import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.server.tools.security.ConnectorLaunchSigner;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What an access token that carries {@code node} and {@code actions} (the delegated, key-bound access of a connector, EDUC-5) may do. A pure
 * function of method, path, query, node and actions, deliberately a short allow list: everything that is not named here is refused (fail closed).
 * <ul>
 *   <li>read ({@code actions} contains {@code read}): {@code GET /rest/node/v1/nodes/-home-/{node}/metadata} and
 *       {@code GET /eduservlet/download?nodeId={node}} (no {@code nodeIds}, no foreign {@code repositoryId});</li>
 *   <li>write ({@code actions} contains {@code write}): {@code POST /rest/node/v1/nodes/-home-/{node}/textContent} and
 *       {@code POST /rest/node/v1/nodes/-home-/{node}/content}, with the query parameters {@code mimetype} and {@code versionComment} only.</li>
 * </ul>
 * Only the one node of the token. The path is matched exactly: segment by segment, no trailing or empty segment, no {@code .} / {@code ..}, no
 * encoded slash, backslash or path parameter, and the decoded node id must be equal to the node of the token.
 */
public final class DelegatedAccessPolicy {

    public static final String HOME_REPOSITORY = "-home-";

    private static final String NODE_SEGMENT_PLACEHOLDER = "{node}";
    private static final List<String> REST_NODES = List.of("rest", "node", "v1", "nodes", HOME_REPOSITORY, NODE_SEGMENT_PLACEHOLDER);
    private static final List<String> DOWNLOAD = List.of("eduservlet", "download");
    private static final Set<String> WRITE_QUERY_PARAMETERS = Set.of("mimetype", "versionComment");

    private final String homeAppId;

    /**
     * @param homeAppId the app id of this repository, accepted as {@code repositoryId} next to {@code -home-}
     */
    public DelegatedAccessPolicy(String homeAppId) {
        this.homeAppId = homeAppId;
    }

    /**
     * @param method  the HTTP method
     * @param path    the raw (not decoded) path of the request without the context path, e.g. {@code /rest/node/v1/nodes/-home-/abc/metadata}
     * @param query   the decoded query parameters, see {@link #parseQuery}; null (a query that could not be decoded) is refused
     * @param node    the {@code node} claim of the token
     * @param actions the {@code actions} claim of the token
     * @return true if the request is covered by the token
     */
    public boolean isAllowed(String method, String path, Map<String, List<String>> query, String node, Collection<String> actions) {
        if (StringUtils.isBlank(node) || actions == null || method == null || query == null) {
            return false;
        }
        Map<String, List<String>> params = query;
        List<String> segments = segments(path);
        if (segments == null) {
            return false;
        }
        if (segments.size() == REST_NODES.size() + 1 && matchesRestNode(segments, node)) {
            String action = segments.get(REST_NODES.size());
            return switch (action) {
                case "metadata" -> "GET".equals(method) && actions.contains(ConnectorLaunchSigner.ACT_READ);
                case "textContent", "content" -> "POST".equals(method) && actions.contains(ConnectorLaunchSigner.ACT_WRITE)
                        && WRITE_QUERY_PARAMETERS.containsAll(params.keySet());
                default -> false;
            };
        }
        if (segments.equals(DOWNLOAD)) {
            return "GET".equals(method) && actions.contains(ConnectorLaunchSigner.ACT_READ) && isDownloadOf(params, node);
        }
        return false;
    }

    private static boolean matchesRestNode(List<String> segments, String node) {
        for (int i = 0; i < REST_NODES.size(); i++) {
            String expected = REST_NODES.get(i);
            if (!(NODE_SEGMENT_PLACEHOLDER.equals(expected) ? node.equals(segments.get(i)) : expected.equals(segments.get(i)))) {
                return false;
            }
        }
        return true;
    }

    private boolean isDownloadOf(Map<String, List<String>> params, String node) {
        if (!node.equals(single(params, "nodeId")) || params.containsKey("nodeIds")) {
            return false;
        }
        List<String> repositories = params.get("repositoryId");
        if (repositories == null) {
            return true;
        }
        String repository = single(params, "repositoryId");
        return repository != null && (HOME_REPOSITORY.equals(repository) || repository.equals(homeAppId));
    }

    private static String single(Map<String, List<String>> params, String name) {
        List<String> values = params.get(name);
        return values != null && values.size() == 1 ? values.get(0) : null;
    }

    /**
     * Splits a raw path into its decoded segments, or null if the path has any form this policy does not match: it must start with a slash and has
     * no empty (also no trailing) segment, no path parameter, no backslash, and a segment must not become a slash, backslash, {@code .} or
     * {@code ..} when decoded.
     */
    static List<String> segments(String path) {
        if (path == null || !path.startsWith("/") || path.contains(";") || path.contains("\\")) {
            return null;
        }
        String[] raw = path.substring(1).split("/", -1);
        java.util.ArrayList<String> decoded = new java.util.ArrayList<>(raw.length);
        for (String segment : raw) {
            if (segment.isEmpty()) {
                return null;
            }
            String value;
            try {
                value = UriUtils.decode(segment, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return null;
            }
            if (value.isEmpty() || value.equals(".") || value.equals("..") || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0
                    || value.indexOf(';') >= 0 || value.chars().anyMatch(Character::isISOControl)) {
                return null;
            }
            decoded.add(value);
        }
        return decoded;
    }

    /**
     * Parses a raw query string into decoded parameters. A parameter that cannot be decoded makes the whole query unusable (null), which the policy
     * does not allow.
     */
    public static Map<String, List<String>> parseQuery(String rawQuery) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (StringUtils.isEmpty(rawQuery)) {
            return result;
        }
        for (String pair : rawQuery.split("&", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            try {
                String name = UriUtils.decode((eq < 0 ? pair : pair.substring(0, eq)).replace('+', ' '), StandardCharsets.UTF_8);
                String value = eq < 0 ? "" : UriUtils.decode(pair.substring(eq + 1).replace('+', ' '), StandardCharsets.UTF_8);
                result.computeIfAbsent(name, k -> new java.util.ArrayList<>()).add(value);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return result;
    }
}
