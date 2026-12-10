package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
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
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client);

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
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client);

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
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(client));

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
        IllegalArgumentException algorithmError = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(algorithm));
        IllegalArgumentException urlError = assertThrows(IllegalArgumentException.class, () -> RegisteredClientMapper.toRegisteredClient(url));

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
        RegisteredClient registered = RegisteredClientMapper.toRegisteredClient(client);

        // Assert
        assertEquals("{noop}secret", registered.getClientSecret());
        assertNull(registered.getClientSettings().getJwkSetUrl());
        assertTrue(registered.getTokenSettings().isReuseRefreshTokens());
    }

    @Test
    void theCompositeAsksTheStaticClientsFirstAndThenTheFurtherSources() {
        // Arrange
        RegisteredClient configured = RegisteredClientMapper.toRegisteredClient(connector());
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
}
