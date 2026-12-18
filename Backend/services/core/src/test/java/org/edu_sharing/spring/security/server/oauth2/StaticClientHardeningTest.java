package org.edu_sharing.spring.security.server.oauth2;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks of the static clients at startup and on a refresh of the configuration (F-008 AC-33, AC-34, AC-38, AC-39, AC-40, AC-41). */
class StaticClientHardeningTest {

    private static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";
    private static final String MCP = "https://mcp.example.org/mcp";

    private static OAuth2Config.Client client(String id, String secret) {
        OAuth2Config.Client client = new OAuth2Config.Client();
        client.setClientId(id);
        client.setClientSecret(secret);
        client.setAuthorizationGrantTypes(List.of("authorization_code"));
        client.setRedirectUri("https://client.example.org/callback");
        return client;
    }

    private static OAuth2Config.Client publicClient(String id) {
        OAuth2Config.Client client = client(id, "");
        client.setClientAuthenticationMethod("none");
        return client;
    }

    private static ListAppender<ILoggingEvent> capture(Class<?> logging) {
        Logger logger = (Logger) LoggerFactory.getLogger(logging);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        return appender;
    }

    private static void release(Class<?> logging, ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(logging)).detachAppender(appender);
    }

    private static List<String> messages(ListAppender<ILoggingEvent> appender, Level level) {
        return appender.list.stream().filter(event -> event.getLevel() == level).map(ILoggingEvent::getFormattedMessage).toList();
    }

    /** The client repository built from the clients, like at startup or on a refresh. */
    private static ClientSources repositoryOf(List<OAuth2Config.Client> clients) {
        OAuth2Config config = new OAuth2Config();
        config.setClients(clients);
        OAuth2ConfigService configService = Mockito.mock(OAuth2ConfigService.class);
        Mockito.when(configService.getDefaultConfig()).thenReturn(config);
        ApplicationInfo home = Mockito.mock(ApplicationInfo.class);
        Mockito.when(home.getBaseUrl()).thenReturn("http://repository-service:8080");
        Mockito.when(home.getClientBaseUrl()).thenReturn("https://repo.example.org/edu-sharing");
        OAuth2AuthorizationServerConfig underTest = new OAuth2AuthorizationServerConfig();
        underTest.oAuth2ConfigService = configService;
        try (MockedStatic<ApplicationInfoList> infos = Mockito.mockStatic(ApplicationInfoList.class)) {
            infos.when(ApplicationInfoList::getHomeRepository).thenReturn(home);
            return underTest.registeredClientRepository();
        }
    }

    @Test
    @DisplayName("F-008 AC-33 a static client whose resources or exchangeFrom is the client id of another static client is dropped with an error, at startup and on a refresh")
    void aStaticClientNamingAnotherStaticClientIsDropped() {
        // Arrange
        OAuth2Config.Client holder = client(MCP, "{noop}holder");
        OAuth2Config.Client naming = client("naming", "{noop}naming");
        naming.setResources(List.of(MCP));
        OAuth2Config.Client exchanging = client("exchanging", "{noop}exchanging");
        exchanging.setAuthorizationGrantTypes(List.of("urn:ietf:params:oauth:grant-type:token-exchange"));
        exchanging.setExchangeFrom(List.of(MCP));
        OAuth2Config.Client harmless = client("harmless", "{noop}harmless");
        harmless.setResources(List.of("https://other.example.org/mcp"));
        ListAppender<ILoggingEvent> log = capture(RegisteredClientMapper.class);
        try {
            // Act
            List<OAuth2Config.Client> kept = RegisteredClientMapper.dropClientsNamingOtherClients(List.of(holder, naming, exchanging, harmless));
            ClientSources atStartup = repositoryOf(List.of(holder, naming, exchanging, harmless));
            ClientSources afterRefresh = repositoryOf(List.of(holder, harmless));

            // Assert
            assertEquals(List.of(holder, harmless), kept);
            assertNull(atStartup.findByClientId("naming"));
            assertNull(atStartup.findByClientId("exchanging"));
            assertNotNull(atStartup.findByClientId(MCP));
            assertNotNull(atStartup.findByClientId("harmless"));
            assertNotNull(afterRefresh.findByClientId("harmless"));
            assertTrue(messages(log, Level.ERROR).stream().anyMatch(m -> m.contains("naming") && m.contains(MCP)), messages(log, Level.ERROR).toString());
            assertTrue(messages(log, Level.ERROR).stream().anyMatch(m -> m.contains("exchanging")));
        } finally {
            release(RegisteredClientMapper.class, log);
        }
    }

    @Test
    @DisplayName("F-008 AC-33 a client that names its own id as resource is not another static client")
    void aClientNamingItsOwnIdIsNotDropped() {
        // Arrange
        OAuth2Config.Client own = client(MCP, "{noop}own");
        own.setResources(List.of(MCP));

        // Act
        List<OAuth2Config.Client> kept = RegisteredClientMapper.dropClientsNamingOtherClients(List.of(own));

        // Assert
        assertEquals(List.of(own), kept);
    }

    @Test
    @DisplayName("F-008 AC-34 an entry of clientIdMetadataDocuments whose resources contain the client id of a static client is dropped with an error, at startup and on a refresh")
    void anEntryNamingAStaticClientAsResourceIsDropped() {
        // Arrange
        OAuth2Config.Entry naming = entry("https://assistant.example.org/client.json", MCP);
        OAuth2Config.Entry fine = entry("https://other.example.org/client.json", "https://resource.example.org/mcp");
        OAuth2Config config = new OAuth2Config();
        config.setClients(List.of(client(MCP, "{noop}holder")));
        config.getClientIdMetadataDocuments().setEntries(List.of(naming, fine));
        OAuth2ConfigService service = Mockito.spy(new OAuth2ConfigService());
        Mockito.doReturn(config).when(service).getDefaultConfig();
        ListAppender<ILoggingEvent> log = capture(ClientIdMetadataConfig.class);
        try {
            // Act
            ClientIdMetadataConfig atStartup = service.getClientIdMetadataConfig("https://repo.example.org/edu-sharing", REST_AUDIENCE);
            config.setClients(List.of());
            ClientIdMetadataConfig afterRefresh = service.getClientIdMetadataConfig("https://repo.example.org/edu-sharing", REST_AUDIENCE);
            ClientIdMetadataConfig withIds = ClientIdMetadataConfig.of(List.of(naming, fine), null, REST_AUDIENCE, Set.of(MCP));

            // Assert
            assertTrue(atStartup.findByClientId(naming.getClientId()).isEmpty());
            assertTrue(atStartup.findByClientId(fine.getClientId()).isPresent());
            assertTrue(afterRefresh.findByClientId(naming.getClientId()).isPresent(), "the static client is gone after the refresh");
            assertTrue(withIds.findByClientId(naming.getClientId()).isEmpty());
            assertTrue(messages(log, Level.ERROR).stream().anyMatch(m -> m.contains(naming.getClientId()) && m.contains(MCP)), messages(log, Level.ERROR).toString());
        } finally {
            release(ClientIdMetadataConfig.class, log);
        }
    }

    private static OAuth2Config.Entry entry(String clientId, String resource) {
        OAuth2Config.Entry entry = new OAuth2Config.Entry();
        entry.setClientId(clientId);
        entry.setResources(List.of(resource));
        entry.setScopes(List.of("mcp:read"));
        return entry;
    }

    @Test
    @DisplayName("F-008 AC-38 the metadata list none when a static public client is configured, the CIMD flag stays bound to the list")
    void aStaticPublicClientMakesTheMetadataListNone() {
        // Arrange
        ClientSources withPublic = repositoryOf(List.of(publicClient("browser-plugin"), client("confidential", "{noop}secret")));
        ClientSources withoutPublic = repositoryOf(List.of(client("confidential", "{noop}secret")));
        ClientSources dropped = repositoryOf(List.of(publicClient("browser-plugin"), client("confidential", "plain")));
        java.util.Map<String, Object> claims = new java.util.HashMap<>();

        // Act
        boolean publicConfigured = withPublic.hasStaticPublicClient();
        boolean noPublic = withoutPublic.hasStaticPublicClient();
        boolean stillPublic = dropped.hasStaticPublicClient();
        List<String> methods = methodsOf(new AuthorizationServerMetadataCustomizer(() -> false, withPublic::hasStaticPublicClient), claims);

        // Assert
        assertTrue(publicConfigured);
        assertFalse(noPublic);
        assertTrue(stillPublic, "another client that is dropped does not change that");
        assertTrue(methods.contains("none"));
        assertNull(claims.get(AuthorizationServerMetadataCustomizer.CLIENT_ID_METADATA_DOCUMENT_SUPPORTED), "the flag needs the list");
    }

    private static List<String> methodsOf(AuthorizationServerMetadataCustomizer customizer, java.util.Map<String, Object> claims) {
        org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata.Builder builder =
                org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata.builder().issuer("https://repo.example.org/edu-sharing")
                        .authorizationEndpoint("https://repo.example.org/edu-sharing/oauth2server/authorize")
                        .tokenEndpoint("https://repo.example.org/edu-sharing/oauth2server/token")
                        .responseType("code");
        customizer.accept(builder);
        org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata metadata = builder.build();
        claims.putAll(metadata.getClaims());
        return metadata.getTokenEndpointAuthenticationMethods();
    }

    @Test
    @DisplayName("F-008 AC-39 a static client with a {noop} secret is logged as a warning with its client id, never the secret, and keeps working")
    void aNoopSecretIsWarnedAboutWithoutTheSecret() {
        // Arrange
        OAuth2Config.Client noop = client("dev-client", "{noop}very-secret-value");
        OAuth2Config.Client hashed = client("prod-client", new BCryptPasswordEncoder().encode("another-secret"));
        hashed.setClientSecret("{bcrypt}" + hashed.getClientSecret());
        ListAppender<ILoggingEvent> log = capture(RegisteredClientMapper.class);
        try {
            // Act
            RegisteredClient mapped = RegisteredClientMapper.toRegisteredClient(noop, REST_AUDIENCE);
            RegisteredClient mappedHashed = RegisteredClientMapper.toRegisteredClient(hashed, REST_AUDIENCE);

            // Assert
            assertEquals("{noop}very-secret-value", mapped.getClientSecret());
            assertNotNull(mappedHashed.getClientSecret());
            List<String> warnings = messages(log, Level.WARN);
            assertEquals(1, warnings.size(), warnings.toString());
            assertTrue(warnings.get(0).contains("dev-client"));
            assertFalse(warnings.stream().anyMatch(m -> m.contains("very-secret-value")));
            assertFalse(warnings.stream().anyMatch(m -> m.contains("prod-client")));
        } finally {
            release(RegisteredClientMapper.class, log);
        }
    }

    @Test
    @DisplayName("F-008 AC-40 a static client whose secret has no prefix of an encoding known to the delegating password encoder is dropped with an error")
    void aSecretWithoutAKnownEncodingDropsTheClient() {
        // Arrange
        OAuth2Config.Client plain = client("plain", "no-prefix-secret");
        OAuth2Config.Client unknown = client("unknown", "{rot13}abc");
        OAuth2Config.Client bcrypt = client("bcrypt", "{bcrypt}" + new BCryptPasswordEncoder().encode("secret"));
        OAuth2Config.Client pbkdf2 = client("pbkdf2", "{pbkdf2@SpringSecurity_v5_8}not-a-real-hash");
        ListAppender<ILoggingEvent> log = capture(OAuth2AuthorizationServerConfig.class);
        try {
            // Act
            IllegalArgumentException withoutPrefix = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(plain, REST_AUDIENCE));
            IllegalArgumentException unknownPrefix = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(unknown, REST_AUDIENCE));
            ClientSources repository = repositoryOf(List.of(plain, unknown, bcrypt));

            // Assert
            assertFalse(withoutPrefix.getMessage().contains("no-prefix-secret"), "the secret is never in a message");
            assertFalse(unknownPrefix.getMessage().contains("abc"));
            assertNull(repository.findByClientId("plain"));
            assertNull(repository.findByClientId("unknown"));
            assertNotNull(repository.findByClientId("bcrypt"));
            assertNotNull(RegisteredClientMapper.toRegisteredClient(pbkdf2, REST_AUDIENCE), "a known encoding with a body that is no hash is the operator's affair");
            List<String> errors = messages(log, Level.ERROR);
            assertTrue(errors.stream().anyMatch(m -> m.contains("plain")), errors.toString());
            assertTrue(errors.stream().anyMatch(m -> m.contains("unknown")));
            assertFalse(errors.stream().anyMatch(m -> m.contains("no-prefix-secret") || m.contains("rot13")));
        } finally {
            release(OAuth2AuthorizationServerConfig.class, log);
        }
    }

    @Test
    @DisplayName("F-008 AC-41 pkce is required for every static client with resources, and the existing rules stay")
    void pkceIsRequiredForAClientWithResources() {
        // Arrange
        OAuth2Config.Client withResources = client("with-resources", "{noop}secret");
        withResources.setResources(List.of(MCP));
        withResources.setRequireProofKey(false);
        OAuth2Config.Client confidential = client("confidential", "{noop}secret");
        OAuth2Config.Client patterns = client("patterns", "{noop}secret");
        patterns.setRedirectUriPatterns(List.of("https://*.example.org/"));
        OAuth2Config.Client asked = client("asked", "{noop}secret");
        asked.setRequireProofKey(true);

        // Act
        boolean resourcesClient = RegisteredClientMapper.toRegisteredClient(withResources, REST_AUDIENCE).getClientSettings().isRequireProofKey();
        boolean confidentialClient = RegisteredClientMapper.toRegisteredClient(confidential, REST_AUDIENCE).getClientSettings().isRequireProofKey();
        boolean patternClient = RegisteredClientMapper.toRegisteredClient(patterns, REST_AUDIENCE).getClientSettings().isRequireProofKey();
        boolean publicOne = RegisteredClientMapper.toRegisteredClient(publicClient("public"), REST_AUDIENCE).getClientSettings().isRequireProofKey();
        boolean askedClient = RegisteredClientMapper.toRegisteredClient(asked, REST_AUDIENCE).getClientSettings().isRequireProofKey();

        // Assert
        assertTrue(resourcesClient);
        assertFalse(confidentialClient, "pkce stays optional for other confidential clients");
        assertTrue(patternClient);
        assertTrue(publicOne);
        assertTrue(askedClient);
        assertEquals(Set.of(ClientAuthenticationMethod.CLIENT_SECRET_BASIC),
                RegisteredClientMapper.toRegisteredClient(withResources, REST_AUDIENCE).getClientAuthenticationMethods());
    }
}
