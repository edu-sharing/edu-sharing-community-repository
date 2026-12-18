package org.edu_sharing.spring.security.server.oauth2.cimd;

import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The allow-list of Client ID Metadata Documents (F-005 AC-1 to AC-5): the exact client ids the operator named, each with the resources and
 * scopes the client may get. With an empty list the feature is off.
 */
@Slf4j
public final class ClientIdMetadataConfig {

    /**
     * One allowed client.
     *
     * @param clientId  the exact url of the document
     * @param resources the resource servers (F-001) the client may get tokens for, never empty
     * @param scopes    the scopes the client may get, never empty
     */
    public record AllowedClient(String clientId, List<String> resources, List<String> scopes) {
    }

    private final Map<String, AllowedClient> byClientId;
    private final Map<String, AllowedClient> byId;

    private ClientIdMetadataConfig(Map<String, AllowedClient> byClientId) {
        this.byClientId = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(byClientId));
        Map<String, AllowedClient> ids = new LinkedHashMap<>();
        byClientId.values().forEach(client -> ids.put(ClientIdMetadataRegisteredClientMapper.idOf(client.clientId()), client));
        this.byId = java.util.Collections.unmodifiableMap(ids);
    }

    /** The configuration of a deployment without the feature. */
    public static ClientIdMetadataConfig empty() {
        return new ClientIdMetadataConfig(Map.of());
    }

    /**
     * Maps the entries. An invalid entry is logged as an error and left out, the others stay registered (AC-2).
     *
     * @param issuer       the issuer of the authorization server, which no entry may name; null if it is not known
     * @param restAudience the audience of the REST API, which no entry may list as resource; null if it is not known
     */
    public static ClientIdMetadataConfig of(Collection<OAuth2Config.Entry> entries, String issuer, String restAudience) {
        return of(entries, issuer, restAudience, java.util.Set.of());
    }

    /**
     * @param staticClientIds the client ids of the static clients, which no entry may list as resource (F-008 AC-34)
     */
    public static ClientIdMetadataConfig of(Collection<OAuth2Config.Entry> entries, String issuer, String restAudience,
                                            java.util.Set<String> staticClientIds) {
        Map<String, AllowedClient> allowed = new LinkedHashMap<>();
        if (entries != null) {
            for (OAuth2Config.Entry entry : entries) {
                String clientId = entry == null ? null : entry.getClientId();
                try {
                    AllowedClient client = toAllowedClient(entry, issuer, restAudience, staticClientIds);
                    if (allowed.containsKey(client.clientId())) {
                        throw new IllegalArgumentException("the client id appears twice, the first entry is kept");
                    }
                    allowed.put(client.clientId(), client);
                } catch (RuntimeException e) {
                    log.error("the client id metadata document entry {} is invalid and will not be available: {}", clientId, e.getMessage());
                }
            }
        }
        if (allowed.isEmpty()) {
            log.info("no client id metadata documents are allowed, the feature is off");
        }
        return new ClientIdMetadataConfig(allowed);
    }

    private static AllowedClient toAllowedClient(OAuth2Config.Entry entry, String issuer, String restAudience,
                                                 java.util.Set<String> staticClientIds) {
        if (entry == null) {
            throw new IllegalArgumentException("the entry is empty");
        }
        String clientId = entry.getClientId();
        checkClientId(clientId);
        if (clientId.equals(issuer)) {
            throw new IllegalArgumentException("the client id is the issuer of the authorization server");
        }
        List<String> resources = entry.getResources() == null ? List.of() : List.copyOf(entry.getResources());
        if (resources.isEmpty()) {
            throw new IllegalArgumentException("resources is empty");
        }
        // F-001 AC-2 and AC-27
        ResourceBinding.requireValidResources(resources, restAudience);
        // F-008 AC-34: a resource that is the client id of a static client would let the entry get tokens meant for that client's audience
        for (String resource : resources) {
            if (staticClientIds.contains(resource)) {
                throw new IllegalArgumentException("a resource is the client id of a static client: " + resource);
            }
        }
        List<String> scopes = entry.getScopes() == null ? List.of() : List.copyOf(entry.getScopes());
        if (scopes.isEmpty() || scopes.stream().anyMatch(scope -> scope == null || scope.isBlank())) {
            throw new IllegalArgumentException("scopes is empty or has a blank entry");
        }
        return new AllowedClient(clientId, resources, scopes);
    }

    /** An absolute https url with a path and without fragment, user info and dot segments. */
    private static void checkClientId(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("the client id is missing");
        }
        URI uri;
        try {
            uri = new URI(clientId);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("the client id is not a url");
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getHost().isEmpty()) {
            throw new IllegalArgumentException("the client id is not an absolute https url");
        }
        if (uri.getRawPath() == null || uri.getRawPath().isEmpty()) {
            throw new IllegalArgumentException("the client id has no path");
        }
        if (uri.getRawFragment() != null || clientId.contains("#")) {
            throw new IllegalArgumentException("the client id has a fragment");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("the client id has user info");
        }
        boolean dotSegment = Arrays.stream(uri.getRawPath().split("/", -1))
                .anyMatch(segment -> segment.equals(".") || segment.equals("..")
                        || segment.equalsIgnoreCase("%2e") || segment.equalsIgnoreCase("%2e%2e")
                        || segment.equalsIgnoreCase(".%2e") || segment.equalsIgnoreCase("%2e."));
        if (dotSegment) {
            throw new IllegalArgumentException("the client id has a dot segment");
        }
    }

    /** Whether any client is allowed; if not, the feature is off (AC-3). */
    public boolean isEnabled() {
        return !byClientId.isEmpty();
    }

    /** The allowed client with exactly this client id (AC-5), empty for any other. */
    public Optional<AllowedClient> findByClientId(String clientId) {
        return Optional.ofNullable(clientId == null ? null : byClientId.get(clientId));
    }

    /** The allowed client with this id (AC-6). */
    public Optional<AllowedClient> findById(String id) {
        return Optional.ofNullable(id == null ? null : byId.get(id));
    }

    public Collection<AllowedClient> clients() {
        return byClientId.values();
    }
}
