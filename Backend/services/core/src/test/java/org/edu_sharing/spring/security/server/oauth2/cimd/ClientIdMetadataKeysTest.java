package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2PersistenceTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The keys of a {@code jwks_uri} in the cache entry of a client metadata document (F-008 AC-36, AC-37, AC-50 to AC-52). */
class ClientIdMetadataKeysTest {

    private static final Duration STALE_MAX_AGE = Duration.ofDays(7);

    private final TestClock clock = new TestClock();
    private final OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
    private final JdbcTemplate jdbc = database.jdbcTemplate();
    private final CacheManager cacheManager = new ConcurrentMapCacheManager();
    /** The status and the key set the server answers on /jwks. */
    private final AtomicInteger jwksStatus = new AtomicInteger(200);
    private final AtomicReference<JWKSet> jwks = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        database.initializeSchema();
    }

    private static ECKey key(String kid) throws Exception {
        return new ECKeyGenerator(Curve.P_256).keyID(kid).generate();
    }

    private static JWKSet publicSet(ECKey... keys) {
        return new JWKSet(java.util.Arrays.stream(keys).map(key -> (com.nimbusds.jose.jwk.JWK) key.toPublicJWK()).toList());
    }

    private void serve(TestHttpsServer server, String documentExtra, String cacheControl) {
        String clientId = server.url("/doc");
        String extra = documentExtra.replace("JWKS_URI", server.url("/jwks"));
        server.respond("/doc", 200, "{\"client_id\":\"" + clientId + "\",\"client_name\":\"Keys\",\"redirect_uris\":[\"https://client.example.org/callback\"]"
                + extra + "}", "Cache-Control", cacheControl);
        server.on("/jwks", exchange -> TestHttpsServer.send(exchange, jwksStatus.get(), jwks.get().toString()));
    }

    private static final String PRIVATE_KEY_JWT_WITH_URI = ",\"token_endpoint_auth_method\":\"private_key_jwt\",\"jwks_uri\":\"JWKS_URI\"";

    private ClientIdMetadataDocumentStore store(TestHttpsServer server, CacheManager shared) {
        return new ClientIdMetadataDocumentStore(server.fetcher(clock), new ClientIdMetadataDocumentValidator(clock), jdbc, clock, STALE_MAX_AGE, shared);
    }

    private static String kidsOf(ClientIdMetadataDocument document) {
        return document.jwks().getKeys().stream().map(key -> key.getKeyID()).sorted().toList().toString();
    }

    private ClientIdMetadataDocumentStore.CachedDocument entry(String clientId) {
        return cacheManager.getCache(ClientIdMetadataDocumentStore.CACHE).get(clientId, ClientIdMetadataDocumentStore.CachedDocument.class);
    }

    @Test
    @DisplayName("F-008 AC-36 keys from the jwks_uri are fetched again after one hour, whatever the cache headers say, and the entry keeps the fetch time")
    void keysAreFetchedAgainAfterOneHour() throws Exception {
        // Arrange
        ECKey first = key("first");
        ECKey second = key("second");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(first));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            ClientIdMetadataDocument atStart = store.resolve(clientId).orElseThrow();
            java.time.Instant fetchedAtStart = clock.instant();
            ClientIdMetadataDocumentStore.CachedDocument entryAtStart = entry(clientId);

            // Act
            clock.advance(Duration.ofMinutes(59));
            ClientIdMetadataDocument beforeAnHour = store.resolve(clientId).orElseThrow();
            int keyRequestsBeforeAnHour = server.requestCount("/jwks");
            jwks.set(publicSet(second));
            clock.advance(Duration.ofMinutes(2));
            ClientIdMetadataDocument afterAnHour = store.resolve(clientId).orElseThrow();

            // Assert
            assertEquals("[first]", kidsOf(atStart));
            assertEquals("[first]", kidsOf(beforeAnHour));
            assertEquals(1, keyRequestsBeforeAnHour, "within the hour the keys of the entry are used");
            assertEquals("[second]", kidsOf(afterAnHour), "a key the client withdrew stops working within the hour");
            assertEquals(2, server.requestCount("/jwks"));
            assertEquals(1, server.requestCount("/doc"), "the document itself keeps its lifetime");
            assertEquals(fetchedAtStart.plus(Duration.ofMinutes(61)), entry(clientId).keysFetchedAt(), "the entry keeps the fetch time of the keys");
            assertEquals(fetchedAtStart, entryAtStart.keysFetchedAt());
        }
    }

    @Test
    @DisplayName("F-008 AC-37 an unknown kid leads to one fetch per client and 60 seconds, whatever its outcome, then to a check against the fresh keys")
    void anUnknownKidLeadsToOneFetchPerClientAndSixtySeconds() throws Exception {
        // Arrange
        ECKey old = key("old");
        ECKey rotated = key("rotated");
        ECKey third = key("third");
        ECKey fourth = key("fourth");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(old));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            JwtDecoder decoder = decoderOf(store, clientId);
            jwks.set(publicSet(old, rotated, third, fourth));

            // Act
            assertEquals(1, server.requestCount("/jwks"));
            decoder.decode(assertion(rotated));
            int afterRotation = server.requestCount("/jwks");
            JwtException unknownAgain = assertThrows(JwtException.class, () -> decoder.decode(assertion(key("stranger"))));
            int afterSecondUnknown = server.requestCount("/jwks");
            decoder.decode(assertion(third));
            int withinMinute = server.requestCount("/jwks");
            clock.advance(Duration.ofSeconds(61));
            jwksStatus.set(500);
            JwtException failingFetch = assertThrows(JwtException.class, () -> decoder.decode(assertion(key("stranger"))));
            int afterFailingFetch = server.requestCount("/jwks");
            JwtException failedBefore = assertThrows(JwtException.class, () -> decoder.decode(assertion(key("another"))));
            int afterFailedBefore = server.requestCount("/jwks");
            clock.advance(Duration.ofSeconds(61));
            jwksStatus.set(200);
            ECKey lateKey = key("late");
            jwks.set(publicSet(old, rotated, third, fourth, lateKey));
            decoder.decode(assertion(lateKey));

            // Assert
            assertEquals(2, afterRotation, "one fetch for the unknown kid, then the assertion is checked against the fresh keys");
            assertTrue(unknownAgain.getMessage() != null);
            assertEquals(2, afterSecondUnknown, "not a second fetch within 60 seconds, the outcome of the first one does not matter");
            assertEquals(2, withinMinute, "a kid that the fresh keys have is accepted from the keys of the entry, without a fetch");
            assertEquals(3, afterFailingFetch, "after 60 seconds an unknown kid fetches again");
            assertTrue(failingFetch.getMessage() != null);
            assertEquals(3, afterFailedBefore, "a failed fetch counts as well");
            assertTrue(failedBefore.getMessage() != null);
            assertEquals(4, server.requestCount("/jwks"), "after 60 seconds the next unknown kid is fetched, and the key is found");
        }
    }

    @Test
    @DisplayName("F-008 AC-37 an assertion without kid never triggers a fetch and a known kid does not either")
    void anAssertionWithoutKidNeverTriggersAFetch() throws Exception {
        // Arrange
        ECKey old = key("old");
        ECKey unlisted = key("unlisted");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(old));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            JwtDecoder decoder = decoderOf(store, clientId);
            jwks.set(publicSet(old, unlisted));
            clock.advance(Duration.ofSeconds(120));

            // Act
            JwtException withoutKid = assertThrows(JwtException.class, () -> decoder.decode(assertion(unlisted, null)));
            decoder.decode(assertion(old));

            // Assert
            assertTrue(withoutKid.getMessage() != null);
            assertEquals(1, server.requestCount("/jwks"), "neither a missing kid nor a known one fetches");
        }
    }

    @Test
    @DisplayName("F-008 AC-37 the keys for an unknown kid are those of the cache entry when the client has no jwks_uri or no entry")
    void aClientWithoutJwksUriHasNothingToFetch() throws Exception {
        // Arrange
        ECKey inline = key("inline");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(inline));
            serve(server, ",\"token_endpoint_auth_method\":\"private_key_jwt\",\"jwks\":" + publicSet(inline), "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            store.resolve(clientId);

            // Act
            Optional<JWKSet> ofTheDocument = store.keysForUnknownKid(clientId);
            Optional<JWKSet> unknownClient = store(server, new ConcurrentMapCacheManager()).keysForUnknownKid(clientId);

            // Assert
            assertEquals("[inline]", ofTheDocument.orElseThrow().getKeys().stream().map(k -> k.getKeyID()).toList().toString());
            assertTrue(unknownClient.isEmpty());
            assertEquals(0, server.requestCount("/jwks"));
        }
    }

    @Test
    @DisplayName("F-008 AC-50 if the fetch of the keys fails after one hour the keys of the cache entry stay usable")
    void keysOfTheEntryStayUsableWhenTheFetchFails() throws Exception {
        // Arrange
        ECKey only = key("only");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(only));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            store.resolve(clientId);
            clock.advance(Duration.ofMinutes(61));
            jwksStatus.set(500);

            // Act
            ClientIdMetadataDocument afterFailure = store.resolve(clientId).orElseThrow();
            clock.advance(Duration.ofHours(2));
            ClientIdMetadataDocument stillAfterFailure = store.resolve(clientId).orElseThrow();

            // Assert
            assertEquals("[only]", kidsOf(afterFailure));
            assertEquals("[only]", kidsOf(stillAfterFailure));
            assertEquals(1, server.requestCount("/doc"), "the document is within its lifetime");
            assertTrue(server.requestCount("/jwks") >= 2, "the fetch was tried");
        }
    }

    @Test
    @DisplayName("F-008 AC-51 without a cache entry the keys are fetched, a failure makes a client assertion fail with invalid_client and none is not affected")
    void withoutACacheEntryTheKeysAreFetched() throws Exception {
        // Arrange
        ECKey only = key("only");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(only));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=600");
            String clientId = server.url("/doc");
            store(server, cacheManager).resolve(clientId);
            // all nodes were restarted: the table has the document, the cache is empty
            ClientIdMetadataDocumentStore restarted = store(server, new ConcurrentMapCacheManager());
            ClientIdMetadataDocument fetched = restarted.resolve(clientId).orElseThrow();
            int keyRequestsWithKeysUp = server.requestCount("/jwks");
            ClientIdMetadataDocumentStore restartedAgain = store(server, new ConcurrentMapCacheManager());
            jwksStatus.set(500);
            clock.advance(Duration.ofMinutes(5));

            // Act
            ClientIdMetadataDocument withoutKeys = restartedAgain.resolve(clientId).orElseThrow();
            OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class, () -> decoderOf(withoutKeys).decode(assertion(only)));

            // Assert
            assertEquals("[only]", kidsOf(fetched));
            assertEquals(2, keyRequestsWithKeysUp, "the empty cache of the restarted node fetches the keys");
            assertNull(withoutKeys.jwks());
            assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, e.getError().getErrorCode());
        }
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server, ",\"token_endpoint_auth_method\":\"none\"", "max-age=600");
            String clientId = server.url("/doc");
            jwksStatus.set(500);

            // Act
            ClientIdMetadataDocument none = store(server, new ConcurrentMapCacheManager()).resolve(clientId).orElseThrow();

            // Assert
            assertNull(none.jwks());
            assertEquals(0, server.requestCount("/jwks"), "a client with none has no keys to fetch");
        }
    }

    @Test
    @DisplayName("F-008 AC-52 keys inline in the document follow the lifetime of the document, not the hour")
    void inlineKeysFollowTheDocument() throws Exception {
        // Arrange
        ECKey inline = key("inline");
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(key("unused")));
            serve(server, ",\"token_endpoint_auth_method\":\"private_key_jwt\",\"jwks\":" + publicSet(inline), "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            store.resolve(clientId);

            // Act
            clock.advance(Duration.ofHours(5));
            ClientIdMetadataDocument afterHours = store.resolve(clientId).orElseThrow();
            int documentRequestsWithinTheLifetime = server.requestCount("/doc");
            clock.advance(Duration.ofHours(20));
            ClientIdMetadataDocument afterTheLifetime = store.resolve(clientId).orElseThrow();

            // Assert
            assertEquals("[inline]", kidsOf(afterHours));
            assertEquals(1, documentRequestsWithinTheLifetime, "no request for the document within its lifetime");
            assertEquals(0, server.requestCount("/jwks"), "nothing is fetched for inline keys");
            assertEquals("[inline]", kidsOf(afterTheLifetime));
            assertEquals(2, server.requestCount("/doc"), "after the lifetime the document is fetched again");
        }
    }

    @Test
    @DisplayName("F-005 AC-38 the cache entry keeps the fetch time of the keys and survives Java serialization with it")
    void theEntryKeepsTheFetchTimeOfTheKeys() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(key("only")));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=600");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            store.resolve(clientId);
            ClientIdMetadataDocumentStore.CachedDocument cached = entry(clientId);

            // Act: what Hazelcast does with the value
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(cached);
            }
            Object copy;
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                copy = in.readObject();
            }

            // Assert
            assertEquals(clock.instant(), cached.keysFetchedAt());
            assertEquals(cached, copy);
            assertEquals(clock.instant(), ((ClientIdMetadataDocumentStore.CachedDocument) copy).keysFetchedAt());
        }
    }

    @Test
    @DisplayName("F-005 AC-39 within the lifetime no request is made for the document, only the keys follow the hour")
    void withinTheLifetimeNoRequestIsMadeForTheDocument() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            jwks.set(publicSet(key("only")));
            serve(server, PRIVATE_KEY_JWT_WITH_URI, "max-age=86400");
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server, cacheManager);
            store.resolve(clientId);

            // Act
            clock.advance(Duration.ofMinutes(30));
            store.resolve(clientId);
            clock.advance(Duration.ofHours(3));
            store.resolve(clientId);

            // Assert
            assertEquals(1, server.requestCount("/doc"));
            assertEquals(2, server.requestCount("/jwks"), "once with the document, once when the keys were older than an hour");
        }
    }

    private JwtDecoder decoderOf(ClientIdMetadataDocumentStore store, String clientId) {
        ClientIdMetadataDocument document = store.resolve(clientId).orElseThrow();
        RegisteredClient client = ClientIdMetadataRegisteredClientMapper.toRegisteredClient(
                new ClientIdMetadataConfig.AllowedClient(clientId, List.of("https://mcp.example.org/mcp"), List.of("mcp")), document);
        return new ClientIdMetadataClientAssertionDecoderFactory(c -> jwt -> OAuth2TokenValidatorResult.success(), store::keysForUnknownKid)
                .createDecoder(client);
    }

    private JwtDecoder decoderOf(ClientIdMetadataDocument document) {
        RegisteredClient client = ClientIdMetadataRegisteredClientMapper.toRegisteredClient(
                new ClientIdMetadataConfig.AllowedClient(document.clientId(), List.of("https://mcp.example.org/mcp"), List.of("mcp")), document);
        return new ClientIdMetadataClientAssertionDecoderFactory(c -> jwt -> OAuth2TokenValidatorResult.success()).createDecoder(client);
    }

    private static String assertion(ECKey signer) throws Exception {
        return assertion(signer, signer.getKeyID());
    }

    private static String assertion(ECKey signer, String kid) throws Exception {
        JWSHeader.Builder header = new JWSHeader.Builder(JWSAlgorithm.ES256);
        if (kid != null) {
            header.keyID(kid);
        }
        SignedJWT jwt = new SignedJWT(header.build(), new JWTClaimsSet.Builder().subject("client").jwtID("1").expirationTime(new Date(4_000_000_000_000L)).build());
        jwt.sign(new ECDSASigner(signer));
        return jwt.serialize();
    }
}
