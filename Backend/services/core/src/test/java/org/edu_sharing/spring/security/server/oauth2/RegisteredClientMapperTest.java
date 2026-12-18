package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RegisteredClientMapperTest {

    private static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";

    private static OAuth2Config.Client clientWithResources(List<String> resources) {
        OAuth2Config.Client client = new OAuth2Config.Client();
        client.setClientId("mcp-client");
        client.setClientSecret("{noop}secret");
        client.setAuthorizationGrantTypes(List.of("authorization_code"));
        client.setRedirectUri("https://client.example.org/callback");
        client.setResources(resources);
        return client;
    }

    private static OAuth2Config.Client connector() {
        OAuth2Config.Client client = new OAuth2Config.Client();
        client.setClientId("connector-1");
        client.setClientAuthenticationMethod("private_key_jwt");
        client.setJwkSetUrl("https://connector.example.org/jwks.json");
        client.setAuthorizationGrantTypes(List.of("urn:ietf:params:oauth:grant-type:token-exchange", "refresh_token"));
        return client;
    }

    @Test
    void mapsAConnectorClientWithItsKeysAndDefaults() {
        // Arrange
        OAuth2Config.Client client = connector();

        // Act
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE);

        // Assert
        assertTrue(registered.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.PRIVATE_KEY_JWT));
        assertEquals("https://connector.example.org/jwks.json", registered.getClientSettings().getJwkSetUrl());
        assertEquals(SignatureAlgorithm.ES256, registered.getClientSettings().getTokenEndpointAuthenticationSigningAlgorithm());
        assertTrue(registered.getAuthorizationGrantTypes().contains(AuthorizationGrantType.TOKEN_EXCHANGE));
        assertEquals(Duration.ofMinutes(5), registered.getTokenSettings().getAccessTokenTimeToLive());
        assertFalse(registered.getTokenSettings().isReuseRefreshTokens());
    }

    @Test
    void takesAConfiguredAlgorithmAndLifetime() {
        // Arrange
        OAuth2Config.Client client = connector();
        client.setTokenEndpointAuthenticationSigningAlgorithm("RS256");
        client.setAccessTokenExpires("PT2M");

        // Act
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE);

        // Assert
        assertEquals(SignatureAlgorithm.RS256, registered.getClientSettings().getTokenEndpointAuthenticationSigningAlgorithm());
        assertEquals(Duration.ofMinutes(2), registered.getTokenSettings().getAccessTokenTimeToLive());
    }

    @Test
    void refusesAPrivateKeyJwtClientWithoutAJwkSetUrl() {
        // Arrange
        OAuth2Config.Client client = connector();
        client.setJwkSetUrl("");

        // Act
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE));

        // Assert
        assertTrue(e.getMessage().contains("jwkSetUrl"));
    }

    @Test
    void refusesAnUnknownSigningAlgorithmAndANonHttpJwkSetUrl() {
        // Arrange
        OAuth2Config.Client algorithm = connector();
        algorithm.setTokenEndpointAuthenticationSigningAlgorithm("HS256");
        OAuth2Config.Client url = connector();
        url.setJwkSetUrl("file:///etc/passwd");

        // Act
        IllegalArgumentException algorithmError = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(algorithm, REST_AUDIENCE));
        IllegalArgumentException urlError = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(url, REST_AUDIENCE));

        // Assert
        assertNotNull(algorithmError);
        assertNotNull(urlError);
    }

    @Test
    void aClientWithASecretStaysAsItWas() {
        // Arrange
        OAuth2Config.Client client = new OAuth2Config.Client();
        client.setClientId("test-client");
        client.setClientSecret("{noop}secret");
        client.setAuthorizationGrantTypes(List.of("authorization_code"));
        client.setRedirectUri("https://client.example.org/callback");

        // Act
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE);

        // Assert
        assertEquals("{noop}secret", registered.getClientSecret());
        assertNull(registered.getClientSettings().getJwkSetUrl());
        assertTrue(registered.getTokenSettings().isReuseRefreshTokens());
    }

    @Test
    void theCompositeAsksTheStaticClientsFirstAndThenTheFurtherSources() {
        // Arrange
        RegisteredClient configured = RegisteredClientMapper.toRegisteredClient(connector(), REST_AUDIENCE);
        RegisteredClient shadowing = RegisteredClient.from(configured).clientSettings(
                org.springframework.security.oauth2.server.authorization.settings.ClientSettings.builder().jwkSetUrl("https://evil.example.org/jwks").build()).build();
        RegisteredClient discovered = RegisteredClient.from(configured).id("d").clientId("discovered").build();
        RegisteredClientRepository staticClients = new InMemoryRegisteredClientRepository(configured);
        RegisteredClientRepository further = new InMemoryRegisteredClientRepository(shadowing, discovered);
        CompositeRegisteredClientRepository underTest = new CompositeRegisteredClientRepository(staticClients, List.of(further));

        // Act
        RegisteredClient first = underTest.findByClientId("connector-1");
        RegisteredClient second = underTest.findByClientId("discovered");
        RegisteredClient unknown = underTest.findByClientId("nobody");

        // Assert
        assertEquals("https://connector.example.org/jwks.json", first.getClientSettings().getJwkSetUrl());
        assertEquals("discovered", second.getClientId());
        assertNull(unknown);
    }

    @Test
    @DisplayName("F-001 AC-1 stores the resources of a client as client setting")
    void storesTheResourcesOfAClientAsClientSetting() {
        // Arrange
        OAuth2Config.Client client = clientWithResources(List.of("https://mcp.example.org/mcp", "http://localhost:8080/api"));

        // Act
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE);

        // Assert
        assertEquals(List.of("https://mcp.example.org/mcp", "http://localhost:8080/api"), ResourceBinding.resources(registered));
        assertEquals(List.of("https://mcp.example.org/mcp", "http://localhost:8080/api"),
                registered.getClientSettings().getSetting(ResourceBinding.SETTING_RESOURCES));
    }

    @Test
    @DisplayName("F-001 AC-2 rejects a resource that is not an absolute http(s) url without fragment")
    void rejectsAResourceThatIsNotAnAbsoluteHttpUrlWithoutFragment() {
        // Arrange
        List<String> invalid = List.of("mcp.example.org/mcp", "/mcp", "ftp://mcp.example.org/mcp", "urn:example:mcp",
                "https://mcp.example.org/mcp#section", "not a url", "");
        OAuth2Config.Client valid = clientWithResources(List.of("https://mcp.example.org/mcp"));

        // Act
        List<RuntimeException> errors = invalid.stream().map(resource -> assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(clientWithResources(List.of("https://mcp.example.org/ok", resource)), REST_AUDIENCE))).collect(java.util.stream.Collectors.toList());
        RegisteredClient other = RegisteredClientMapper.toRegisteredClient(valid, REST_AUDIENCE);

        // Assert
        assertEquals(invalid.size(), errors.size());
        assertEquals(List.of("https://mcp.example.org/mcp"), ResourceBinding.resources(other));
    }

    @Test
    @DisplayName("F-001 AC-3 sets no resource setting for a client without resources")
    void setsNoResourceSettingForAClientWithoutResources() {
        // Arrange
        OAuth2Config.Client withoutList = clientWithResources(List.of());
        OAuth2Config.Client defaultList = clientWithResources(null);
        defaultList.setResources(new java.util.ArrayList<>());

        // Act
        RegisteredClient empty = RegisteredClientMapper.toRegisteredClient(withoutList, REST_AUDIENCE);
        RegisteredClient defaults = RegisteredClientMapper.toRegisteredClient(defaultList, REST_AUDIENCE);

        // Assert
        assertNull(empty.getClientSettings().getSetting(ResourceBinding.SETTING_RESOURCES));
        assertNull(defaults.getClientSettings().getSetting(ResourceBinding.SETTING_RESOURCES));
        assertTrue(ResourceBinding.resources(empty).isEmpty());
    }

    @Test
    @DisplayName("F-001 AC-26 rejects resources on a connector-like client")
    void rejectsResourcesOnAConnectorLikeClient() {
        // Arrange
        OAuth2Config.Client client = connector();
        client.setResources(List.of("https://mcp.example.org/mcp"));

        // Act
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE));
        RegisteredClient withoutResources = RegisteredClientMapper.toRegisteredClient(connector(), REST_AUDIENCE);

        // Assert
        assertTrue(e.getMessage().contains("connector"));
        assertNotNull(withoutResources);
    }

    @Test
    @DisplayName("F-001 AC-27 rejects the rest audience as resource")
    void rejectsTheRestAudienceAsResource() {
        // Arrange
        OAuth2Config.Client client = clientWithResources(List.of("https://mcp.example.org/mcp", REST_AUDIENCE));
        OAuth2Config.Client similar = clientWithResources(List.of(REST_AUDIENCE + "/"));

        // Act
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE));
        RegisteredClient exactComparisonOnly = RegisteredClientMapper.toRegisteredClient(similar, REST_AUDIENCE);

        // Assert
        assertTrue(e.getMessage().contains(REST_AUDIENCE));
        assertEquals(List.of(REST_AUDIENCE + "/"), ResourceBinding.resources(exactComparisonOnly));
    }
    private static OAuth2Config.Client exchangingClient(List<String> exchangeFrom) {
        OAuth2Config.Client client = new OAuth2Config.Client();
        client.setClientId("mcp-server");
        client.setClientSecret("{noop}secret");
        client.setAuthorizationGrantTypes(List.of("urn:ietf:params:oauth:grant-type:token-exchange"));
        client.setExchangeFrom(exchangeFrom);
        return client;
    }

    @Test
    @DisplayName("F-002 AC-1 stores exchangeFrom of a client as client setting")
    void storesExchangeFromOfAClientAsClientSetting() {
        // Arrange
        OAuth2Config.Client secret = exchangingClient(List.of("https://mcp.example.org/mcp", "http://localhost:8080/api"));
        OAuth2Config.Client key = connector();
        key.setExchangeFrom(List.of("https://mcp.example.org/mcp"));

        // Act
        RegisteredClient withSecret = RegisteredClientMapper.toRegisteredClient(secret, REST_AUDIENCE);
        RegisteredClient withKey = RegisteredClientMapper.toRegisteredClient(key, REST_AUDIENCE);

        // Assert
        assertEquals(List.of("https://mcp.example.org/mcp", "http://localhost:8080/api"), ResourceBinding.exchangeFrom(withSecret));
        assertEquals(List.of("https://mcp.example.org/mcp", "http://localhost:8080/api"),
                withSecret.getClientSettings().getSetting(ResourceBinding.SETTING_EXCHANGE_FROM));
        assertEquals(List.of("https://mcp.example.org/mcp"), ResourceBinding.exchangeFrom(withKey));
    }

    @Test
    @DisplayName("F-002 AC-2 rejects an exchangeFrom entry that is not an absolute http(s) url without fragment")
    void rejectsAnExchangeFromEntryThatIsNotAnAbsoluteHttpUrlWithoutFragment() {
        // Arrange
        List<String> invalid = List.of("mcp.example.org/mcp", "/mcp", "ftp://mcp.example.org/mcp", "urn:example:mcp",
                "https://mcp.example.org/mcp#section", "not a url", "");
        OAuth2Config.Client valid = exchangingClient(List.of("https://mcp.example.org/mcp"));

        // Act
        List<RuntimeException> errors = invalid.stream().map(entry -> assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(exchangingClient(List.of("https://mcp.example.org/ok", entry)), REST_AUDIENCE)))
                .collect(java.util.stream.Collectors.toList());
        RegisteredClient other = RegisteredClientMapper.toRegisteredClient(valid, REST_AUDIENCE);

        // Assert
        assertEquals(invalid.size(), errors.size());
        assertEquals(List.of("https://mcp.example.org/mcp"), ResourceBinding.exchangeFrom(other));
    }

    @Test
    @DisplayName("F-002 AC-3 sets no exchange setting for a client without exchangeFrom")
    void setsNoExchangeSettingForAClientWithoutExchangeFrom() {
        // Arrange
        OAuth2Config.Client empty = exchangingClient(List.of());
        OAuth2Config.Client none = exchangingClient(null);

        // Act
        RegisteredClient withEmpty = RegisteredClientMapper.toRegisteredClient(empty, REST_AUDIENCE);
        RegisteredClient withNone = RegisteredClientMapper.toRegisteredClient(none, REST_AUDIENCE);

        // Assert
        assertNull(withEmpty.getClientSettings().getSetting(ResourceBinding.SETTING_EXCHANGE_FROM));
        assertNull(withNone.getClientSettings().getSetting(ResourceBinding.SETTING_EXCHANGE_FROM));
        assertTrue(ResourceBinding.exchangeFrom(withEmpty).isEmpty());
        assertTrue(ResourceBinding.exchangeFrom(withNone).isEmpty());
    }

    @Test
    @DisplayName("F-002 AC-4 rejects exchangeFrom on a client that is not confidential")
    void rejectsExchangeFromOnAClientThatIsNotConfidential() {
        // Arrange
        OAuth2Config.Client publicClient = exchangingClient(List.of("https://mcp.example.org/mcp"));
        publicClient.setClientAuthenticationMethod("none");
        OAuth2Config.Client post = exchangingClient(List.of("https://mcp.example.org/mcp"));
        post.setClientAuthenticationMethod("client_secret_post");

        // Act
        IllegalArgumentException none = assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(publicClient, REST_AUDIENCE));
        IllegalArgumentException other = assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(post, REST_AUDIENCE));

        // Assert
        assertTrue(none.getMessage().contains("confidential"));
        assertTrue(other.getMessage().contains("confidential"));
    }

    @Test
    @DisplayName("F-002 AC-5 rejects exchangeFrom on a client without the token exchange grant")
    void rejectsExchangeFromOnAClientWithoutTheTokenExchangeGrant() {
        // Arrange
        OAuth2Config.Client client = exchangingClient(List.of("https://mcp.example.org/mcp"));
        client.setAuthorizationGrantTypes(List.of("client_credentials"));

        // Act
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE));

        // Assert
        assertTrue(e.getMessage().contains("token exchange"));
    }

    @Test
    @DisplayName("F-002 AC-6 rejects the rest audience in exchangeFrom")
    void rejectsTheRestAudienceInExchangeFrom() {
        // Arrange
        OAuth2Config.Client client = exchangingClient(List.of("https://mcp.example.org/mcp", REST_AUDIENCE));

        // Act
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE));

        // Assert
        assertTrue(e.getMessage().contains(REST_AUDIENCE));
    }

    @Test
    @DisplayName("F-002 AC-7 a client with exchangeFrom is not a connector")
    void aClientWithExchangeFromIsNotAConnector() {
        // Arrange
        OAuth2Config.Client client = connector();
        client.setExchangeFrom(List.of("https://mcp.example.org/mcp"));
        // a connector with resources is rejected (F-001 AC-26), this client has none

        // Act
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE);

        // Assert
        assertTrue(registered.getTokenSettings().isReuseRefreshTokens());
    }

    @Test
    @DisplayName("F-002 AC-40 rejects a client with resources and exchangeFrom")
    void rejectsAClientWithResourcesAndExchangeFrom() {
        // Arrange
        OAuth2Config.Client client = exchangingClient(List.of("https://mcp.example.org/mcp"));
        client.setResources(List.of("https://other.example.org/mcp"));

        // Act
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RegisteredClientMapper.toRegisteredClient(client, REST_AUDIENCE));

        // Assert
        assertTrue(e.getMessage().contains("resources"));
    }

    @Test
    @DisplayName("F-008 AC-15 maps the maximum age of the refresh token of a static client to a client setting, refuses one that is not positive")
    void mapsTheMaximumAgeOfTheRefreshTokenOfAStaticClient() {
        // Arrange
        OAuth2Config.Client withAge = clientWithResources(List.of());
        withAge.setRefreshTokenMaxAge(Duration.ofDays(90));
        OAuth2Config.Client withoutAge = clientWithResources(List.of());
        OAuth2Config.Client zero = clientWithResources(List.of());
        zero.setRefreshTokenMaxAge(Duration.ZERO);

        // Act
        RegisteredClient mapped = RegisteredClientMapper.toRegisteredClient(withAge, REST_AUDIENCE);
        RegisteredClient unset = RegisteredClientMapper.toRegisteredClient(withoutAge, REST_AUDIENCE);

        // Assert
        assertEquals(Duration.ofDays(90), mapped.getClientSettings().getSetting(RefreshTokenGuard.SETTING_REFRESH_TOKEN_MAX_AGE));
        assertNull(unset.getClientSettings().getSetting(RefreshTokenGuard.SETTING_REFRESH_TOKEN_MAX_AGE));
        assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(zero, REST_AUDIENCE));
    }
}
