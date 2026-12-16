package org.edu_sharing.spring.security.server.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.mockito.Mockito;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompositeRegisteredClientRepositoryTest {

    private static RegisteredClient client(String id, String clientId, String secret) {
        return RegisteredClient.withId(id)
                .clientId(clientId)
                .clientSecret(secret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .build();
    }

    private static CompositeRegisteredClientRepository repository(RegisteredClient... clients) {
        return new CompositeRegisteredClientRepository(new InMemoryRegisteredClientRepository(List.of(clients)), List.of());
    }

    @Test
    @DisplayName("a client with a {noop} secret authenticates with client_secret_basic although spring saves it to upgrade the encoding")
    void aClientWithANoopSecretAuthenticatesWithClientSecretBasic() {
        // Arrange
        CompositeRegisteredClientRepository repository = repository(client("1", "mcp-server", "{noop}the-secret"));
        ClientSecretAuthenticationProvider provider = new ClientSecretAuthenticationProvider(repository, Mockito.mock(OAuth2AuthorizationService.class));
        provider.setPasswordEncoder(PasswordEncoderFactories.createDelegatingPasswordEncoder());
        OAuth2ClientAuthenticationToken request = new OAuth2ClientAuthenticationToken("mcp-server",
                ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "the-secret", null);

        // Act
        OAuth2ClientAuthenticationToken result = (OAuth2ClientAuthenticationToken) provider.authenticate(request);

        // Assert
        assertTrue(result.isAuthenticated());
        assertEquals("mcp-server", result.getRegisteredClient().getClientId());
        assertEquals("{noop}the-secret", repository.findByClientId("mcp-server").getClientSecret());
    }

    @Test
    @DisplayName("saving a client that is already known is ignored and the configured secret stays")
    void savingAKnownClientIsIgnored() {
        // Arrange
        CompositeRegisteredClientRepository repository = repository(client("1", "known", "{noop}configured"));

        // Act
        repository.save(client("1", "known", "{bcrypt}upgraded"));

        // Assert
        assertEquals("{noop}configured", repository.findByClientId("known").getClientSecret());
    }

    @Test
    @DisplayName("saving a client that no repository knows is still refused")
    void savingAnUnknownClientIsRefused() {
        // Arrange
        CompositeRegisteredClientRepository repository = repository(client("1", "known", "{noop}configured"));

        // Act
        assertThrows(UnsupportedOperationException.class, () -> repository.save(client("2", "unknown", "{noop}x")));

        // Assert
        assertNull(repository.findByClientId("unknown"));
    }
}
