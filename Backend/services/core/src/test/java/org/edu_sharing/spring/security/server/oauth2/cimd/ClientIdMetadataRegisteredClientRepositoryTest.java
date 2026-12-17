package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2PersistenceTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientIdMetadataRegisteredClientRepositoryTest {

    private final TestClock clock = new TestClock();
    private final OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
    private final JdbcTemplate jdbc = database.jdbcTemplate();
    private final AtomicInteger resolutions = new AtomicInteger();

    @BeforeEach
    void setUp() {
        database.initializeSchema();
    }

    private ClientIdMetadataDocumentStore store(TestHttpsServer server) {
        // counts every host resolution of the fetcher, which is one per outbound request
        SafeDocumentFetcher fetcher = new SafeDocumentFetcher(host -> {
            resolutions.incrementAndGet();
            return new InetAddress[]{InetAddress.getLoopbackAddress()};
        }, TestHttpsServer.NO_PROXY, server.sslContext(), clock, SafeDocumentFetcher.CONNECT_TIMEOUT, SafeDocumentFetcher.READ_TIMEOUT, true);
        return new ClientIdMetadataDocumentStore(fetcher, new ClientIdMetadataDocumentValidator(clock), jdbc, clock, Duration.ofDays(7),
                new ConcurrentMapCacheManager());
    }

    private static ClientIdMetadataConfig config(String... clientIds) {
        return ClientIdMetadataConfig.of(java.util.Arrays.stream(clientIds).map(id -> {
            OAuth2Config.Entry entry = new OAuth2Config.Entry();
            entry.setClientId(id);
            entry.setResources(List.of("https://mcp.example.org/mcp"));
            entry.setScopes(List.of("mcp"));
            return entry;
        }).toList(), "https://repository.example.org/edu-sharing", "https://repository.example.org/edu-sharing/rest");
    }

    private static String document(String clientId, String extra) {
        return "{\"client_id\":\"" + clientId + "\",\"client_name\":\"Example\",\"redirect_uris\":[\"https://client.example.org/callback\"]"
                + extra + "}";
    }

    private static ECKey publicKey(String kid) throws Exception {
        return new com.nimbusds.jose.jwk.gen.ECKeyGenerator(com.nimbusds.jose.jwk.Curve.P_256).keyID(kid).generate().toPublicJWK();
    }

    @Test
    @DisplayName("F-005 AC-5 resolves only listed client ids and fetches nothing for others")
    void resolvesOnlyListedClientIdsAndFetchesNothingForOthers() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            String listed = server.url("/doc");
            server.respond("/doc", 200, document(listed, ""), "Cache-Control", "max-age=600");
            server.respond("/other", 200, document(server.url("/other"), ""));
            server.respond("/doc2", 200, document(server.url("/doc2"), ""));
            ClientIdMetadataRegisteredClientRepository repository = new ClientIdMetadataRegisteredClientRepository(config(listed), store(server));

            // Act
            RegisteredClient byClientId = repository.findByClientId(listed);
            RegisteredClient byId = repository.findById(ClientIdMetadataRegisteredClientMapper.idOf(listed));
            int resolvedForListed = resolutions.get();
            List<RegisteredClient> others = java.util.stream.Stream.of(server.url("/other"), server.url("/doc2"), server.url("/doc/"), listed + "?x=1",
                            server.url("/do"), "https://evil.example.org/doc", "static-client", "", null)
                    .map(repository::findByClientId).toList();
            RegisteredClient otherId = repository.findById(ClientIdMetadataRegisteredClientMapper.idOf(server.url("/other")));
            RegisteredClient unknownId = repository.findById("unknown");

            // Assert
            assertNotNull(byClientId);
            assertEquals(listed, byClientId.getClientId());
            assertEquals(ClientIdMetadataRegisteredClientMapper.idOf(listed), byClientId.getId());
            assertEquals(byClientId.getId(), byId.getId());
            assertEquals(1, resolvedForListed, "the second lookup came from the memory of the store");
            assertTrue(others.stream().allMatch(java.util.Objects::isNull));
            assertNull(otherId);
            assertNull(unknownId);
            assertEquals(1, resolutions.get(), "no outbound request for any other client id");
            assertEquals(0, server.requestCount("/other"));
            assertEquals(0, server.requestCount("/doc2"));
            assertThrows(UnsupportedOperationException.class, () -> repository.save(byClientId));
        }
    }

    @Test
    @DisplayName("F-005 AC-26 fetches jwks_uri of the client host safely or uses embedded jwks")
    void fetchesJwksUriOfTheClientHostSafelyOrUsesEmbeddedJwks() throws Exception {
        // Arrange
        ECKey fetchedKey = publicKey("fetched");
        ECKey embeddedKey = publicKey("embedded");
        try (TestHttpsServer server = new TestHttpsServer()) {
            String viaUri = server.url("/via-uri");
            String embedded = server.url("/embedded");
            String otherHost = server.url("/other-host");
            String brokenKeys = server.url("/broken-keys");
            String jwksUri = server.url("/jwks");
            String privateKeyJwt = ",\"token_endpoint_auth_method\":\"private_key_jwt\"";
            server.respond("/via-uri", 200, document(viaUri, privateKeyJwt + ",\"jwks_uri\":\"" + jwksUri + "\""), "Cache-Control", "max-age=600");
            server.respond("/embedded", 200, document(embedded, privateKeyJwt + ",\"jwks\":" + new JWKSet(embeddedKey).toString()));
            server.respond("/other-host", 200, document(otherHost, privateKeyJwt + ",\"jwks_uri\":\"https://evil.example.org/jwks\""));
            server.respond("/broken-keys", 200, document(brokenKeys, privateKeyJwt + ",\"jwks_uri\":\"" + server.url("/broken-jwks") + "\""));
            server.respond("/jwks", 200, new JWKSet(fetchedKey).toString());
            server.respond("/broken-jwks", 500, "{}");
            ClientIdMetadataRegisteredClientRepository repository = new ClientIdMetadataRegisteredClientRepository(
                    config(viaUri, embedded, otherHost, brokenKeys), store(server));

            // Act
            RegisteredClient viaUriClient = repository.findByClientId(viaUri);
            JWKSet fetched = repository.findJwkSet(viaUri).orElseThrow();
            RegisteredClient embeddedClient = repository.findByClientId(embedded);
            JWKSet used = repository.findJwkSet(embedded).orElseThrow();
            RegisteredClient otherHostClient = repository.findByClientId(otherHost);
            RegisteredClient brokenClient = repository.findByClientId(brokenKeys);

            // Assert
            assertEquals(Set_of(ClientAuthenticationMethod.PRIVATE_KEY_JWT), viaUriClient.getClientAuthenticationMethods());
            assertEquals("fetched", fetched.getKeys().get(0).getKeyID());
            assertEquals(1, server.requestCount("/jwks"), "fetched once with the document, the safe fetcher");
            assertEquals("application/json", server.requests().stream().filter(r -> r.path().equals("/jwks")).findFirst().orElseThrow().header("Accept"));
            assertNotNull(embeddedClient);
            assertEquals("embedded", used.getKeys().get(0).getKeyID(), "an embedded jwks is used as it is");
            assertNull(otherHostClient, "a jwks_uri of another host rejects the document");
            assertNull(brokenClient, "a jwks_uri that cannot be fetched is a failed fetch, and there is no stored document");
            assertEquals(1, server.requestCount("/broken-jwks"));
            assertEquals(0, server.requestCount("/embedded-jwks"));
        }
    }

    private static <T> java.util.Set<T> Set_of(T value) {
        return java.util.Set.of(value);
    }

    @Test
    @DisplayName("F-005 AC-26 fetches jwks_uri of the client host safely or uses embedded jwks")
    void aJwksUriThatFailsLaterKeepsTheLastGoodDocumentAndItsKeys() throws Exception {
        // Arrange
        ECKey key = publicKey("fetched");
        try (TestHttpsServer server = new TestHttpsServer()) {
            String clientId = server.url("/doc");
            String body = document(clientId, ",\"token_endpoint_auth_method\":\"private_key_jwt\",\"jwks_uri\":\"" + server.url("/jwks") + "\"");
            server.respond("/doc", 200, body, "Cache-Control", "max-age=600");
            java.util.concurrent.atomic.AtomicInteger jwksStatus = new java.util.concurrent.atomic.AtomicInteger(200);
            server.on("/jwks", exchange -> TestHttpsServer.send(exchange, jwksStatus.get(), new JWKSet(key).toString()));
            ClientIdMetadataRegisteredClientRepository repository = new ClientIdMetadataRegisteredClientRepository(config(clientId), store(server));
            assertEquals("fetched", repository.findJwkSet(clientId).orElseThrow().getKeys().get(0).getKeyID());
            clock.advance(Duration.ofMinutes(11));
            jwksStatus.set(500);

            // Act
            RegisteredClient client = repository.findByClientId(clientId);

            // Assert
            assertNotNull(client, "handled like a failed fetch of the document: the last good document is used");
            assertEquals("fetched", repository.findJwkSet(clientId).orElseThrow().getKeys().get(0).getKeyID());
        }
    }

    @Test
    @DisplayName("F-005 AC-42 a removed entry is unresolvable at once")
    void aRemovedEntryIsUnresolvableAtOnce() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            String clientId = server.url("/doc");
            server.respond("/doc", 200, document(clientId, ""), "Cache-Control", "max-age=86400");
            ClientIdMetadataDocumentStore store = store(server);
            ClientIdMetadataRegisteredClientRepository before = new ClientIdMetadataRegisteredClientRepository(config(clientId), store);
            assertNotNull(before.findByClientId(clientId));
            int rowsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM " + ClientIdMetadataDocumentStore.TABLE, Integer.class);
            int requestsBefore = server.requestCount("/doc");

            // Act: the configuration was refreshed, the entry is gone; the store still holds the document in memory and in the table
            ClientIdMetadataRegisteredClientRepository after = new ClientIdMetadataRegisteredClientRepository(config(), store);

            // Assert
            assertEquals(1, rowsBefore);
            assertNull(after.findByClientId(clientId));
            assertNull(after.findById(ClientIdMetadataRegisteredClientMapper.idOf(clientId)));
            assertTrue(after.findDocument(clientId).isEmpty());
            assertEquals(requestsBefore, server.requestCount("/doc"));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM " + ClientIdMetadataDocumentStore.TABLE, Integer.class), "the row stays, it is not used");
        }
    }
}
