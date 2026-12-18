package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.util.JSONObjectUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.Serializable;
import java.sql.Timestamp;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves the client metadata document of an allowed client: from the cache shared by the cluster while it is fresh (AC-39), else fetched, validated
 * and stored as last good document in the table {@value #TABLE} (AC-38). When the fetch fails, the last good document is used for at most
 * {@code staleMaxAge} beyond its expiry (AC-40, AC-57); a fetched document that is rejected deletes the stored one (AC-41).
 * <p>
 * The caller decides which client ids may be resolved (the allow-list, AC-5, AC-42); this class fetches whatever it is asked for.
 * <p>
 * The keys of a {@code jwks_uri} (AC-26) are fetched together with the document and kept in the cache only: the table holds the document, not
 * the keys. After a restart of the whole cluster and while the host is unreachable, a stored document therefore has no keys until the next
 * successful fetch; a client that allows {@code none} is not affected (F-008 AC-51). The cache entry keeps the time the keys were fetched: they
 * are fetched again once they are older than {@link #KEYS_MAX_AGE}, whatever the lifetime of the document (F-008 AC-36); if that fetch fails the
 * keys of the entry stay in use (F-008 AC-50). Keys inline in the document ({@code jwks}) follow the document (F-008 AC-52). A client assertion with
 * a {@code kid} that is not among the keys can trigger a fetch, at most one per client and {@link #KID_FETCH_INTERVAL} on this node
 * (F-008 AC-37, {@link #keysForUnknownKid}).
 * <p>
 * The cache is the cache {@value #CACHE} of the primary Spring {@link CacheManager} (Hazelcast with the cluster plugin, a local map without it).
 * Spring's cache has no time to live per entry, so a {@link CachedDocument} carries its own expiry. It is plain serializable data (JSON
 * strings) because Hazelcast serializes it. Only clients of the allow-list are resolved (AC-5, AC-42), so the cache is bounded by the size of
 * that list and needs no eviction of its own. The key is the client id.
 */
@Slf4j
public final class ClientIdMetadataDocumentStore {

    public static final String TABLE = "oauth2_client_id_metadata_document";
    public static final String CACHE = "clientIdMetadataDocuments";

    static final Duration MIN_TTL = Duration.ofMinutes(5);
    static final Duration MAX_TTL = Duration.ofHours(24);
    /** F-008 AC-36: the keys of a {@code jwks_uri} are fetched again once they are older than this. */
    static final Duration KEYS_MAX_AGE = Duration.ofHours(1);
    /** F-008 AC-37: the shortest time between two fetches of the keys of a client that an unknown {@code kid} may cause on a node. */
    static final Duration KID_FETCH_INTERVAL = Duration.ofSeconds(60);

    private static final Pattern MAX_AGE = Pattern.compile("(?i)(?:^|[\\s,])max-age\\s*=\\s*\"?([0-9]{1,12})\"?\\s*(?:,|$)");
    private static final Pattern NO_STORE = Pattern.compile("(?i)(?:^|[\\s,])no-store\\s*(?:,|$)");

    /**
     * The cached value: serializable, with only plain fields. {@code jwks} is the key set (public keys) as JSON, null if there is none;
     * {@code keysFetchedAtMillis} is the time the keys were fetched (F-008 AC-36), for inline keys the time of the document.
     */
    record CachedDocument(String document, String jwks, long expiresAtMillis, long keysFetchedAtMillis) implements Serializable {
        private static final long serialVersionUID = 2L;

        Instant expiresAt() {
            return Instant.ofEpochMilli(expiresAtMillis);
        }

        Instant keysFetchedAt() {
            return Instant.ofEpochMilli(keysFetchedAtMillis);
        }
    }

    private final SafeDocumentFetcher fetcher;
    private final ClientIdMetadataDocumentValidator validator;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Duration staleMaxAge;
    private final CacheManager cacheManager;
    /** When the keys of a client were last fetched because of an unknown {@code kid}, on this node (F-008 AC-37). */
    private final Map<String, Instant> kidFetches = new ConcurrentHashMap<>();

    public ClientIdMetadataDocumentStore(SafeDocumentFetcher fetcher, ClientIdMetadataDocumentValidator validator, JdbcTemplate jdbc,
                                         Clock clock, Duration staleMaxAge, CacheManager cacheManager) {
        this.fetcher = fetcher;
        this.validator = validator;
        this.jdbc = jdbc;
        this.clock = clock;
        this.staleMaxAge = staleMaxAge;
        this.cacheManager = cacheManager;
    }

    private Cache cache() {
        Cache cache = cacheManager.getCache(CACHE);
        if (cache == null) {
            throw new IllegalStateException("the cache manager has no cache " + CACHE);
        }
        return cache;
    }

    /** The cached entry, whether fresh or expired; null if there is none or it cannot be read. */
    private CachedDocument cached(String clientId) {
        try {
            return cache().get(clientId, CachedDocument.class);
        } catch (RuntimeException e) {
            log.warn("the cached client id metadata document of {} could not be read: {}", clientId, e.toString());
            return null;
        }
    }

    private void evict(String clientId) {
        try {
            cache().evict(clientId);
        } catch (RuntimeException e) {
            log.warn("the cached client id metadata document of {} could not be evicted: {}", clientId, e.toString());
        }
    }

    private void cachePut(String clientId, ClientIdMetadataDocument document, String body, Instant expiresAt, Instant keysFetchedAt) {
        try {
            String jwks = document.jwks() == null ? null : document.jwks().toString();
            cache().put(clientId, new CachedDocument(body, jwks, expiresAt.toEpochMilli(), keysFetchedAt.toEpochMilli()));
        } catch (RuntimeException e) {
            log.warn("the client id metadata document of {} could not be cached: {}", clientId, e.toString());
        }
    }

    /** Parses a cached value again; empty if it does not (or no longer) holds a valid document. */
    private Optional<ClientIdMetadataDocument> parse(String clientId, CachedDocument cached) {
        try {
            ClientIdMetadataDocumentValidator.Result result = validator.check(clientId, JSONObjectUtils.parse(cached.document()));
            if (!result.isValid()) {
                return Optional.empty();
            }
            ClientIdMetadataDocument document = result.document();
            if (cached.jwks() != null) {
                document = document.withJwks(JWKSet.parse(cached.jwks()));
            }
            return Optional.of(document);
        } catch (ParseException | RuntimeException e) {
            log.warn("the cached client id metadata document of {} could not be parsed: {}", clientId, e.toString());
            return Optional.empty();
        }
    }

    /**
     * @return the valid document of the client, empty if there is none (rejected, or not fetchable and no usable stored document)
     */
    public Optional<ClientIdMetadataDocument> resolve(String clientId) {
        Instant now = clock.instant();
        CachedDocument cached = cached(clientId);
        if (cached != null && now.isBefore(cached.expiresAt())) {
            Optional<ClientIdMetadataDocument> document = parse(clientId, cached);
            if (document.isPresent()) {
                return Optional.of(withCurrentKeys(clientId, cached, document.get(), now));
            }
            evict(clientId);
        }
        try {
            FetchedDocument fetched = fetcher.fetch(clientId);
            ClientIdMetadataDocumentValidator.Result result = validator.validate(clientId, fetched.json());
            if (!result.isValid()) {
                // AC-18: the document is not requested again for a while
                fetcher.markRejected(clientId);
                // AC-41: a document that does not say who it is must not stay trusted
                evict(clientId);
                deleteRow(clientId);
                return Optional.empty();
            }
            ClientIdMetadataDocument document = result.document();
            if (document.jwksUri() != null && document.allowsPrivateKeyJwt()) {
                // AC-26: a failure here is a failed fetch of the document
                document = document.withJwks(fetchKeys(document.jwksUri()));
            }
            Instant expiresAt = now.plus(lifetime(fetched.cacheControl()));
            cachePut(clientId, document, fetched.body(), expiresAt, now);
            storeRow(clientId, fetched.body(), now, expiresAt);
            return Optional.of(document);
        } catch (DocumentFetchException e) {
            return lastGood(clientId, now);
        }
    }

    /**
     * F-008 AC-36: a fresh cache entry whose keys of a {@code jwks_uri} are older than {@link #KEYS_MAX_AGE} gets its keys fetched again, whatever
     * the lifetime of the document. If that fails the keys of the entry stay in use (AC-50); the fetcher's back-off keeps a failing host from being
     * asked on every request. Inline keys follow the document (AC-52).
     */
    private ClientIdMetadataDocument withCurrentKeys(String clientId, CachedDocument cached, ClientIdMetadataDocument document, Instant now) {
        if (document.jwksUri() == null || !document.allowsPrivateKeyJwt()) {
            return document;
        }
        if (document.jwks() != null && now.isBefore(cached.keysFetchedAt().plus(KEYS_MAX_AGE))) {
            return document;
        }
        try {
            JWKSet keys = fetchKeys(document.jwksUri());
            cachePut(clientId, document.withJwks(keys), cached.document(), cached.expiresAt(), now);
            return document.withJwks(keys);
        } catch (DocumentFetchException e) {
            log.warn("the keys of {} could not be fetched again, the cached keys stay in use: {}", clientId, e.getMessage());
            return document;
        }
    }

    /**
     * F-008 AC-37: the keys of the client for a client assertion whose {@code kid} is not among the keys it was checked against. The keys of the
     * {@code jwks_uri} are fetched again, at most once per client and {@link #KID_FETCH_INTERVAL} on this node, whatever the outcome of that
     * fetch; when no fetch is made or it fails, the keys of the cache entry are returned. Never called for an assertion without {@code kid}.
     *
     * @return the keys to check the assertion against; empty if the client has no cached document or no keys
     */
    public Optional<JWKSet> keysForUnknownKid(String clientId) {
        Instant now = clock.instant();
        CachedDocument cached = cached(clientId);
        if (cached == null) {
            return Optional.empty();
        }
        Optional<ClientIdMetadataDocument> document = parse(clientId, cached);
        if (document.isEmpty()) {
            return Optional.empty();
        }
        boolean fetch = document.get().jwksUri() != null && document.get().allowsPrivateKeyJwt() && claimKidFetch(clientId, now);
        if (fetch) {
            try {
                JWKSet keys = fetchKeys(document.get().jwksUri());
                cachePut(clientId, document.get().withJwks(keys), cached.document(), cached.expiresAt(), now);
                return Optional.of(keys);
            } catch (DocumentFetchException e) {
                log.warn("the keys of {} could not be fetched for an unknown kid: {}", clientId, e.getMessage());
            }
        }
        return Optional.ofNullable(document.get().jwks());
    }

    /** Whether this node may fetch the keys of the client now; if so, it is noted, before the fetch, so that the outcome does not matter. */
    private boolean claimKidFetch(String clientId, Instant now) {
        boolean[] claimed = {false};
        kidFetches.compute(clientId, (id, last) -> {
            if (last == null || !now.isBefore(last.plus(KID_FETCH_INTERVAL))) {
                claimed[0] = true;
                return now;
            }
            return last;
        });
        return claimed[0];
    }

    private JWKSet fetchKeys(String jwksUri) throws DocumentFetchException {
        JWKSet keys = ClientIdMetadataDocumentValidator.keySetOrNull(fetcher.fetch(jwksUri).json());
        if (keys == null) {
            fetcher.markRejected(jwksUri);
            throw new DocumentFetchException("the answer of jwks_uri is no public key set");
        }
        return keys;
    }

    /** AC-40, AC-57 */
    private Optional<ClientIdMetadataDocument> lastGood(String clientId, Instant now) {
        CachedDocument cached = cached(clientId);
        try {
            List<Map<String, Object>> rows = jdbc.query("SELECT document, expires_at FROM " + TABLE + " WHERE id = ?",
                    (rs, i) -> Map.of("document", rs.getString("document"), "expires_at", rs.getTimestamp("expires_at").toInstant()),
                    ClientIdMetadataRegisteredClientMapper.idOf(clientId));
            if (!rows.isEmpty()) {
                Instant expiresAt = (Instant) rows.get(0).get("expires_at");
                if (!now.isAfter(expiresAt.plus(staleMaxAge))) {
                    ClientIdMetadataDocumentValidator.Result result = validator.check(clientId,
                            JSONObjectUtils.parse((String) rows.get(0).get("document")));
                    if (result.isValid()) {
                        ClientIdMetadataDocument document = result.document();
                        if (cached != null && document.jwksUri() != null) {
                            Optional<ClientIdMetadataDocument> previous = parse(clientId, cached);
                            if (previous.isPresent() && document.jwksUri().equals(previous.get().jwksUri())) {
                                document = document.withJwks(previous.get().jwks());
                            }
                        }
                        log.info("using the stored client id metadata document of {}, it could not be fetched", clientId);
                        return Optional.of(document);
                    }
                }
                return Optional.empty();
            }
        } catch (RuntimeException | ParseException e) {
            log.warn("the stored client id metadata document of {} could not be read: {}", clientId, e.toString());
        }
        if (cached != null && !now.isAfter(cached.expiresAt().plus(staleMaxAge))) {
            return parse(clientId, cached);
        }
        return Optional.empty();
    }

    private void storeRow(String clientId, String body, Instant fetchedAt, Instant expiresAt) {
        String id = ClientIdMetadataRegisteredClientMapper.idOf(clientId);
        try {
            int updated = update(id, clientId, body, fetchedAt, expiresAt);
            if (updated == 0) {
                try {
                    jdbc.update("INSERT INTO " + TABLE + " (id, client_id, document, fetched_at, expires_at) VALUES (?, ?, ?, ?, ?)",
                            id, clientId, body, Timestamp.from(fetchedAt), Timestamp.from(expiresAt));
                } catch (org.springframework.dao.DuplicateKeyException e) {
                    // another node was faster
                    update(id, clientId, body, fetchedAt, expiresAt);
                }
            }
        } catch (RuntimeException e) {
            log.warn("the client id metadata document of {} could not be stored: {}", clientId, e.toString());
        }
    }

    private int update(String id, String clientId, String body, Instant fetchedAt, Instant expiresAt) {
        return jdbc.update("UPDATE " + TABLE + " SET client_id = ?, document = ?, fetched_at = ?, expires_at = ? WHERE id = ?",
                clientId, body, Timestamp.from(fetchedAt), Timestamp.from(expiresAt), id);
    }

    private void deleteRow(String clientId) {
        try {
            jdbc.update("DELETE FROM " + TABLE + " WHERE id = ?", ClientIdMetadataRegisteredClientMapper.idOf(clientId));
        } catch (RuntimeException e) {
            log.warn("the stored client id metadata document of {} could not be deleted: {}", clientId, e.toString());
        }
    }

    /**
     * AC-39: the {@code max-age} of the {@code Cache-Control} header, at least 5 minutes and at most 24 hours; 5 minutes without a usable
     * {@code max-age} (absent, {@code no-store}, unparseable).
     */
    static Duration lifetime(String cacheControl) {
        if (cacheControl == null || NO_STORE.matcher(cacheControl).find()) {
            return MIN_TTL;
        }
        Matcher matcher = MAX_AGE.matcher(cacheControl.toLowerCase(Locale.ROOT));
        if (!matcher.find()) {
            return MIN_TTL;
        }
        Duration maxAge = Duration.ofSeconds(Long.parseLong(matcher.group(1)));
        return maxAge.compareTo(MIN_TTL) < 0 ? MIN_TTL : maxAge.compareTo(MAX_TTL) > 0 ? MAX_TTL : maxAge;
    }
}
