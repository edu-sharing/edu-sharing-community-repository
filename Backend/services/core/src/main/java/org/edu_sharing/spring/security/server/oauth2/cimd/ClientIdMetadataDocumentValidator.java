package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides whether a fetched client metadata document may be trusted (F-005 AC-20 to AC-26). A rejected document is logged at INFO with the
 * reason, once per client id and minute (AC-20).
 */
@Slf4j
public final class ClientIdMetadataDocumentValidator {

    private static final Duration LOG_INTERVAL = Duration.ofMinutes(1);
    private static final Set<String> SUPPORTED_GRANT_TYPES = Set.of(AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
            AuthorizationGrantType.REFRESH_TOKEN.getValue());
    private static final Set<String> SHARED_SECRET_METHODS = Set.of("client_secret_basic", "client_secret_post", "client_secret_jwt");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "[::1]", "localhost");

    /** The outcome: the document, or the reason why it is rejected. */
    public record Result(ClientIdMetadataDocument document, String rejection) {
        public boolean isValid() {
            return document != null;
        }
    }

    private final Clock clock;
    private final Map<String, Instant> lastLogged = new ConcurrentHashMap<>();

    public ClientIdMetadataDocumentValidator(Clock clock) {
        this.clock = clock;
    }

    /** Checks the document and logs a rejection (at most once per client id and minute). */
    public Result validate(String url, Map<String, Object> json) {
        Result result = check(url, json);
        if (!result.isValid()) {
            Instant now = clock.instant();
            Instant last = lastLogged.get(url);
            if (last == null || !now.isBefore(last.plus(LOG_INTERVAL))) {
                lastLogged.put(url, now);
                log.info("the client id metadata document of {} is rejected: {}", url, result.rejection());
            }
        }
        return result;
    }

    /** Checks the document without logging. */
    public Result check(String url, Map<String, Object> json) {
        try {
            return new Result(parse(url, json), null);
        } catch (Rejection e) {
            return new Result(null, e.getMessage());
        }
    }

    private static final class Rejection extends Exception {
        Rejection(String reason) {
            super(reason, null, false, false);
        }
    }

    private static ClientIdMetadataDocument parse(String url, Map<String, Object> json) throws Rejection {
        if (!url.equals(json.get("client_id"))) {
            throw new Rejection("client_id is not the url the document was fetched from");
        }
        if (json.containsKey("client_secret") || json.containsKey("client_secret_expires_at")) {
            throw new Rejection("the document contains a client secret");
        }
        boolean hasJwks = json.get("jwks") != null;
        boolean hasJwksUri = json.get("jwks_uri") != null;
        if (hasJwks && hasJwksUri) {
            throw new Rejection("jwks and jwks_uri are both present");
        }
        String host = hostOf(url);

        List<String> redirectUris = stringList(json.get("redirect_uris"), "redirect_uris");
        if (redirectUris.isEmpty()) {
            throw new Rejection("redirect_uris is missing or empty");
        }
        for (String redirectUri : redirectUris) {
            checkRedirectUri(redirectUri, host);
        }

        Set<String> grantTypes = new LinkedHashSet<>();
        for (String grantType : json.containsKey("grant_types") ? stringList(json.get("grant_types"), "grant_types")
                : List.of(AuthorizationGrantType.AUTHORIZATION_CODE.getValue())) {
            if (SUPPORTED_GRANT_TYPES.contains(grantType)) {
                grantTypes.add(grantType);
            }
        }
        if (grantTypes.isEmpty()) {
            throw new Rejection("grant_types names no grant type that is supported");
        }

        Set<ClientAuthenticationMethod> methods = authenticationMethods(json);
        boolean privateKeyJwt = methods.contains(ClientAuthenticationMethod.PRIVATE_KEY_JWT);
        if (privateKeyJwt && !hasJwks && !hasJwksUri) {
            throw new Rejection("private_key_jwt is allowed but there is neither jwks nor jwks_uri");
        }

        String jwksUri = null;
        if (hasJwksUri) {
            jwksUri = checkJwksUri(json.get("jwks_uri"), host);
        }
        JWKSet jwks = null;
        if (hasJwks && privateKeyJwt) {
            jwks = embeddedJwks(json.get("jwks"));
        }

        Object name = json.get("client_name");
        return new ClientIdMetadataDocument(url, name instanceof String s ? s : null, List.copyOf(redirectUris), Set.copyOf(grantTypes),
                methods, jwks, jwksUri);
    }

    /** AC-24: the allowed methods of both fields together, shared secrets never. */
    private static Set<ClientAuthenticationMethod> authenticationMethods(Map<String, Object> json) throws Rejection {
        Set<ClientAuthenticationMethod> methods = new LinkedHashSet<>();
        Object method = json.get("token_endpoint_auth_method");
        Object supported = json.get("token_endpoint_auth_methods_supported");
        if (method == null && supported == null) {
            methods.add(ClientAuthenticationMethod.NONE);
            return methods;
        }
        if (method != null) {
            if (!(method instanceof String name)) {
                throw new Rejection("token_endpoint_auth_method is not a string");
            }
            if (SHARED_SECRET_METHODS.contains(name)) {
                throw new Rejection("token_endpoint_auth_method is a shared secret method");
            }
            addIfAllowed(methods, name);
        }
        if (supported != null) {
            // shared secret entries are ignored here
            for (String name : stringList(supported, "token_endpoint_auth_methods_supported")) {
                addIfAllowed(methods, name);
            }
        }
        if (methods.isEmpty()) {
            throw new Rejection("no client authentication method of none or private_key_jwt remains");
        }
        return methods;
    }

    private static void addIfAllowed(Set<ClientAuthenticationMethod> methods, String name) {
        if (ClientAuthenticationMethod.NONE.getValue().equals(name)) {
            methods.add(ClientAuthenticationMethod.NONE);
        } else if (ClientAuthenticationMethod.PRIVATE_KEY_JWT.getValue().equals(name)) {
            methods.add(ClientAuthenticationMethod.PRIVATE_KEY_JWT);
        }
    }

    /** AC-21 */
    private static void checkRedirectUri(String redirectUri, String clientHost) throws Rejection {
        URI uri;
        try {
            uri = new URI(redirectUri);
        } catch (URISyntaxException e) {
            throw new Rejection("a redirect uri is not a uri");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawFragment() != null || redirectUri.contains("*")) {
            throw new Rejection("a redirect uri has no host, or has user info, a fragment or a wildcard");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean sameHostHttps = "https".equals(uri.getScheme()) && host.equals(clientHost);
        boolean loopback = "http".equals(uri.getScheme()) && LOOPBACK_HOSTS.contains(host);
        if (!sameHostHttps && !loopback) {
            throw new Rejection("a redirect uri is neither an https uri of the host of the client id nor a loopback uri");
        }
    }

    /** AC-26 */
    private static String checkJwksUri(Object value, String clientHost) throws Rejection {
        if (!(value instanceof String text)) {
            throw new Rejection("jwks_uri is not a string");
        }
        try {
            URI uri = new URI(text);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawFragment() != null
                    || !uri.getHost().toLowerCase(Locale.ROOT).equals(clientHost)) {
                throw new Rejection("jwks_uri is not an https uri of the host of the client id");
            }
        } catch (URISyntaxException e) {
            throw new Rejection("jwks_uri is not a uri");
        }
        return text;
    }

    private static JWKSet embeddedJwks(Object value) throws Rejection {
        if (!(value instanceof Map<?, ?> map)) {
            throw new Rejection("jwks is not an object");
        }
        return parseKeySet(map);
    }

    /** The key set of a {@code jwks} member or of the answer of a {@code jwks_uri}; public keys only. */
    static JWKSet parseKeySet(Map<?, ?> map) throws Rejection {
        try {
            @SuppressWarnings("unchecked")
            JWKSet set = JWKSet.parse((Map<String, Object>) map);
            if (set.getKeys().isEmpty()) {
                throw new Rejection("the key set has no key");
            }
            for (JWK key : set.getKeys()) {
                if (key.isPrivate()) {
                    throw new Rejection("the key set contains a private key");
                }
            }
            return set;
        } catch (java.text.ParseException | RuntimeException e) {
            throw new Rejection("the key set is not valid");
        }
    }

    /** Parses the answer of a {@code jwks_uri}, null if it is no valid public key set. */
    static JWKSet keySetOrNull(Map<String, Object> json) {
        try {
            return parseKeySet(json);
        } catch (Rejection e) {
            return null;
        }
    }

    private static List<String> stringList(Object value, String member) throws Rejection {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new Rejection(member + " is not a list");
        }
        List<String> strings = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof String s)) {
                throw new Rejection(member + " has an entry that is not a string");
            }
            strings.add(s);
        }
        return strings;
    }

    private static String hostOf(String url) throws Rejection {
        try {
            String host = new URI(url).getHost();
            if (host == null) {
                throw new Rejection("the url has no host");
            }
            return host.toLowerCase(Locale.ROOT);
        } catch (URISyntaxException e) {
            throw new Rejection("the url is not a uri");
        }
    }
}
