package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2PersistenceTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientIdMetadataDocumentStoreTest {

    private static final Duration STALE_MAX_AGE = Duration.ofDays(7);

    private final TestClock clock = new TestClock();
    private final OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
    private final JdbcTemplate jdbc = database.jdbcTemplate();

    /** What the server answers for /doc, changed by the tests. */
    private record Answer(int status, String body, String cacheControl, String location) {
        static Answer ok(String body, String cacheControl) {
            return new Answer(200, body, cacheControl, null);
        }
    }

    private final CacheManager cacheManager = new ConcurrentMapCacheManager();
    private final AtomicReference<Answer> answer = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        database.initializeSchema();
    }

    private void serve(TestHttpsServer server) {
        server.on("/doc", exchange -> {
            Answer current = answer.get();
            if (current.cacheControl() != null) {
                exchange.getResponseHeaders().add("Cache-Control", current.cacheControl());
            }
            if (current.location() != null) {
                exchange.getResponseHeaders().add("Location", current.location());
            }
            TestHttpsServer.send(exchange, current.status(), current.body());
        });
    }

    private String document(TestHttpsServer server, String name) {
        return "{\"client_id\":\"" + server.url("/doc") + "\",\"client_name\":\"" + name
                + "\",\"redirect_uris\":[\"https://client.example.org/callback\"]}";
    }

    private ClientIdMetadataDocumentStore store(TestHttpsServer server) {
        return store(server, cacheManager);
    }

    /** A node of its own (own fetcher and back-off) that shares the table and the given cache manager with the other nodes. */
    private ClientIdMetadataDocumentStore store(TestHttpsServer server, CacheManager shared) {
        return new ClientIdMetadataDocumentStore(server.fetcher(clock), new ClientIdMetadataDocumentValidator(clock), jdbc, clock, STALE_MAX_AGE,
                shared);
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("SELECT * FROM " + ClientIdMetadataDocumentStore.TABLE);
    }

    @Test
    @DisplayName("F-005 AC-38 stores a valid document with a shared cache in front")
    void storesAValidDocumentWithASharedCacheInFront() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String body = document(server, "First");
            answer.set(Answer.ok(body, "max-age=3600"));
            ClientIdMetadataDocumentStore store = store(server);
            String clientId = server.url("/doc");

            // Act
            Optional<ClientIdMetadataDocument> first = store.resolve(clientId);
            Optional<ClientIdMetadataDocument> second = store.resolve(clientId);

            // Assert
            assertEquals("First", first.orElseThrow().clientName());
            assertEquals("First", second.orElseThrow().clientName());
            assertEquals(1, server.requestCount("/doc"), "the second answer comes from memory");
            List<Map<String, Object>> rows = rows();
            assertEquals(1, rows.size());
            Map<String, Object> row = rows.get(0);
            assertEquals(ClientIdMetadataRegisteredClientMapper.idOf(clientId), row.get("id"));
            assertEquals(clientId, row.get("client_id"));
            assertEquals(body, row.get("document"));
            assertEquals(clock.instant(), ((Timestamp) toTimestamp(row.get("fetched_at"))).toInstant());
            assertEquals(clock.instant().plus(Duration.ofHours(1)), ((Timestamp) toTimestamp(row.get("expires_at"))).toInstant());
        }
    }

    @Test
    @DisplayName("F-005 AC-41 a rejected document is evicted from the cache shared by the nodes")
    void aRejectedDocumentIsEvictedFromTheSharedCache() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            twoNodesRejectAFetch(server, new ConcurrentMapCacheManager());
        }
    }

    @Test
    @DisplayName("F-005 AC-41 a rejected document is evicted from a Hazelcast cache shared by the nodes")
    void aRejectedDocumentIsEvictedFromAHazelcastCache() throws Exception {
        // Arrange
        com.hazelcast.config.Config config = new com.hazelcast.config.Config();
        config.setClusterName("cimd-test-" + System.nanoTime());
        config.getNetworkConfig().getJoin().getMulticastConfig().setEnabled(false);
        com.hazelcast.core.HazelcastInstance hazelcast = com.hazelcast.core.Hazelcast.newHazelcastInstance(config);
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            twoNodesRejectAFetch(server, new com.hazelcast.spring.cache.HazelcastCacheManager(hazelcast));
        } finally {
            hazelcast.shutdown();
        }
    }

    private void twoNodesRejectAFetch(TestHttpsServer server, CacheManager shared) {
        String clientId = server.url("/doc");
        ClientIdMetadataDocumentStore nodeA = store(server, shared);
        ClientIdMetadataDocumentStore nodeB = store(server, shared);
        answer.set(Answer.ok(document(server, "Good"), "max-age=600"));
        assertEquals("Good", nodeA.resolve(clientId).orElseThrow().clientName());
        assertEquals("Good", nodeB.resolve(clientId).orElseThrow().clientName(), "node B uses the entry of node A");
        assertEquals(1, server.requestCount("/doc"));
        clock.advance(Duration.ofHours(1));
        // the document no longer says who it is, and node A cannot fetch it any more
        answer.set(Answer.ok("{\"client_id\":\"https://other.example.org/x\",\"redirect_uris\":[\"https://client.example.org/cb\"]}", null));

        // Act: node B fetches and rejects it
        Optional<ClientIdMetadataDocument> rejectedByB = nodeB.resolve(clientId);
        answer.set(new Answer(500, "{}", null, null));
        Optional<ClientIdMetadataDocument> onNodeA = nodeA.resolve(clientId);

        // Assert
        assertTrue(rejectedByB.isEmpty());
        assertTrue(onNodeA.isEmpty(), "node A no longer serves the evicted entry as stale document");
        assertEquals(0, rows().size());
    }

    @Test
    @DisplayName("F-005 AC-38 the cached value survives Java serialization and resolves to the same document")
    void theCachedValueSurvivesJavaSerialization() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            answer.set(Answer.ok(document(server, "Good"), "max-age=600"));
            ClientIdMetadataDocumentStore store = store(server);
            ClientIdMetadataDocument original = store.resolve(clientId).orElseThrow();
            ClientIdMetadataDocumentStore.CachedDocument cached = cacheManager.getCache(ClientIdMetadataDocumentStore.CACHE)
                    .get(clientId, ClientIdMetadataDocumentStore.CachedDocument.class);

            // Act: what Hazelcast does with the value
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
                out.writeObject(cached);
            }
            Object copy;
            try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
                copy = in.readObject();
            }
            cacheManager.getCache(ClientIdMetadataDocumentStore.CACHE).put(clientId, copy);
            Optional<ClientIdMetadataDocument> resolved = store.resolve(clientId);

            // Assert
            assertEquals(cached, copy);
            assertEquals(original, resolved.orElseThrow());
            assertEquals(1, server.requestCount("/doc"), "the copy is served from the cache");
        }
    }

    private static Timestamp toTimestamp(Object value) {
        if (value instanceof Timestamp timestamp) {
            return timestamp;
        }
        if (value instanceof java.time.OffsetDateTime offset) {
            return Timestamp.from(offset.toInstant());
        }
        throw new IllegalStateException("unexpected " + value.getClass());
    }

    @Test
    @DisplayName("F-005 AC-39 clamps the cache lifetime and never caches errors")
    void clampsTheCacheLifetimeAndNeverCachesErrors() throws Exception {
        // Arrange / Act / Assert: the lifetime
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime(null));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime(""));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("max-age=0"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("max-age=60"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("max-age=300"));
        assertEquals(Duration.ofMinutes(10), ClientIdMetadataDocumentStore.lifetime("max-age=600"));
        assertEquals(Duration.ofHours(2), ClientIdMetadataDocumentStore.lifetime("public, max-age=7200, must-revalidate"));
        assertEquals(Duration.ofHours(2), ClientIdMetadataDocumentStore.lifetime("MAX-AGE=7200"));
        assertEquals(Duration.ofHours(2), ClientIdMetadataDocumentStore.lifetime("max-age=\"7200\""));
        assertEquals(Duration.ofHours(24), ClientIdMetadataDocumentStore.lifetime("max-age=86400"));
        assertEquals(Duration.ofHours(24), ClientIdMetadataDocumentStore.lifetime("max-age=999999999"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("no-store"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("no-store, max-age=7200"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("max-age=abc"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("max-age=-5"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("s-maxage=7200"));
        assertEquals(Duration.ofMinutes(5), ClientIdMetadataDocumentStore.lifetime("x-max-age=7200"));

        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server);

            // within the lifetime nothing is requested, after it the document is requested again
            answer.set(Answer.ok(document(server, "A"), "max-age=600"));
            assertEquals("A", store.resolve(clientId).orElseThrow().clientName());
            clock.advance(Duration.ofMinutes(9));
            answer.set(Answer.ok(document(server, "B"), "max-age=600"));
            assertEquals("A", store.resolve(clientId).orElseThrow().clientName());
            assertEquals(1, server.requestCount("/doc"));
            clock.advance(Duration.ofMinutes(2));
            assertEquals("B", store.resolve(clientId).orElseThrow().clientName());
            assertEquals(2, server.requestCount("/doc"));

            // no max-age: five minutes
            answer.set(Answer.ok(document(server, "C"), null));
            clock.advance(Duration.ofMinutes(11));
            assertEquals("C", store.resolve(clientId).orElseThrow().clientName());
            clock.advance(Duration.ofMinutes(4));
            assertEquals("C", store.resolve(clientId).orElseThrow().clientName());
            assertEquals(3, server.requestCount("/doc"));
            answer.set(Answer.ok(document(server, "D"), "no-store"));
            clock.advance(Duration.ofMinutes(2));
            assertEquals("D", store.resolve(clientId).orElseThrow().clientName());
        }
    }

    @Test
    @DisplayName("F-005 AC-39 clamps the cache lifetime and never caches errors")
    void anErrorAndARejectedDocumentAreNotCached() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server);
            answer.set(new Answer(500, "{}", "max-age=3600", null));

            // Act
            Optional<ClientIdMetadataDocument> failed = store.resolve(clientId);
            clock.advance(Duration.ofSeconds(61));
            answer.set(Answer.ok("{\"client_id\":\"https://other.example.org/x\",\"redirect_uris\":[\"https://client.example.org/cb\"]}", "max-age=3600"));
            Optional<ClientIdMetadataDocument> rejected = store.resolve(clientId);
            clock.advance(Duration.ofSeconds(61));
            answer.set(Answer.ok(document(server, "Valid"), "max-age=3600"));
            Optional<ClientIdMetadataDocument> valid = store.resolve(clientId);

            // Assert
            assertTrue(failed.isEmpty());
            assertTrue(rejected.isEmpty());
            assertEquals("Valid", valid.orElseThrow().clientName(), "nothing of the error or the rejection was kept");
            assertEquals(3, server.requestCount("/doc"));
        }
    }

    @Test
    @DisplayName("F-005 AC-18 does not refetch a rejected document for 60 seconds")
    void doesNotRefetchARejectedDocumentFor60Seconds() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server);
            answer.set(Answer.ok("{\"client_id\":\"https://other.example.org/x\",\"redirect_uris\":[\"https://client.example.org/cb\"]}", null));

            // Act
            Optional<ClientIdMetadataDocument> rejected = store.resolve(clientId);
            answer.set(Answer.ok(document(server, "Valid"), null));
            clock.advance(Duration.ofSeconds(59));
            Optional<ClientIdMetadataDocument> inWindow = store.resolve(clientId);
            int requestsInWindow = server.requestCount("/doc");
            clock.advance(Duration.ofSeconds(2));
            Optional<ClientIdMetadataDocument> afterwards = store.resolve(clientId);

            // Assert
            assertTrue(rejected.isEmpty());
            assertTrue(inWindow.isEmpty());
            assertEquals(1, requestsInWindow, "no request in the 60 seconds");
            assertEquals("Valid", afterwards.orElseThrow().clientName());
            assertEquals(2, server.requestCount("/doc"));
        }
    }

    @Test
    @DisplayName("F-005 AC-40 a failed fetch uses the last good document of the table")
    void aFailedFetchUsesTheLastGoodDocumentOfTheTable() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            String body = document(server, "Good");
            answer.set(Answer.ok(body, "max-age=600"));
            assertEquals("Good", store(server).resolve(clientId).orElseThrow().clientName());
            Map<String, Object> stored = rows().get(0);
            clock.advance(Duration.ofHours(1));
            String bigBody = "{\"x\":\"" + "a".repeat(6000) + "\"}";
            List<Answer> failures = List.of(
                    new Answer(500, "{}", null, null),
                    new Answer(404, "{}", null, null),
                    new Answer(302, "", null, server.url("/elsewhere")),
                    Answer.ok(bigBody, null),
                    Answer.ok("not json", null));

            for (Answer failure : failures) {
                answer.set(failure);

                // Act: a store of its own each time, as after a restart, a refresh of the configuration or on another cluster node
                Optional<ClientIdMetadataDocument> resolved = store(server).resolve(clientId);

                // Assert
                assertEquals("Good", resolved.orElseThrow().clientName(), "status " + failure.status());
                assertEquals(List.of(stored), rows(), "the failed fetch keeps the stored row as it is");
            }
        }
    }

    @Test
    @DisplayName("F-005 AC-40 a failed fetch uses the last good document of the table")
    void aServerThatIsGoneIsAFailedFetchToo() throws Exception {
        // Arrange
        String clientId;
        ClientIdMetadataDocumentStore restarted;
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            clientId = server.url("/doc");
            answer.set(Answer.ok(document(server, "Good"), "max-age=600"));
            assertEquals("Good", store(server).resolve(clientId).orElseThrow().clientName());
            restarted = store(server);
        }
        clock.advance(Duration.ofHours(1));

        // Act: the server is gone, nothing listens any more
        Optional<ClientIdMetadataDocument> resolved = restarted.resolve(clientId);

        // Assert
        assertEquals("Good", resolved.orElseThrow().clientName());
    }

    @Test
    @DisplayName("F-005 AC-41 a rejected document deletes the stored one")
    void aRejectedDocumentDeletesTheStoredOne() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            ClientIdMetadataDocumentStore store = store(server);
            answer.set(Answer.ok(document(server, "Good"), "max-age=600"));
            assertEquals("Good", store.resolve(clientId).orElseThrow().clientName());
            assertEquals(1, rows().size());
            clock.advance(Duration.ofHours(1));
            // the document no longer says who it is
            answer.set(Answer.ok("{\"client_id\":\"https://other.example.org/x\",\"redirect_uris\":[\"https://client.example.org/cb\"]}", null));

            // Act
            Optional<ClientIdMetadataDocument> rejected = store.resolve(clientId);
            clock.advance(Duration.ofSeconds(61));
            answer.set(new Answer(500, "{}", null, null));
            Optional<ClientIdMetadataDocument> afterwards = store.resolve(clientId);

            // Assert
            assertTrue(rejected.isEmpty());
            assertEquals(0, rows().size());
            assertTrue(afterwards.isEmpty(), "unresolvable until a valid document is fetched");
            clock.advance(Duration.ofSeconds(61));
            answer.set(Answer.ok(document(server, "Again"), null));
            assertEquals("Again", store.resolve(clientId).orElseThrow().clientName());
            assertEquals(1, rows().size());
        }
    }

    @Test
    @DisplayName("F-005 AC-57 a stored document is used at most stale max age beyond its expiry")
    void aStoredDocumentIsUsedAtMostStaleMaxAgeBeyondItsExpiry() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            serve(server);
            String clientId = server.url("/doc");
            answer.set(Answer.ok(document(server, "Good"), "max-age=600"));
            ClientIdMetadataDocumentStore sameNode = store(server);
            assertEquals("Good", sameNode.resolve(clientId).orElseThrow().clientName());
            Instant expiresAt = clock.instant().plus(Duration.ofMinutes(10));
            answer.set(new Answer(500, "{}", null, null));

            // Act / Assert: at the limit it is used, beyond it the client is unresolvable
            clock.advance(Duration.between(clock.instant(), expiresAt.plus(STALE_MAX_AGE)));
            assertEquals("Good", store(server).resolve(clientId).orElseThrow().clientName());
            assertEquals("Good", sameNode.resolve(clientId).orElseThrow().clientName());
            clock.advance(Duration.ofSeconds(1));
            assertTrue(store(server).resolve(clientId).isEmpty());
            assertTrue(sameNode.resolve(clientId).isEmpty());
            assertFalse(rows().isEmpty(), "the stored row stays, it is only not used");
        }
    }
}
