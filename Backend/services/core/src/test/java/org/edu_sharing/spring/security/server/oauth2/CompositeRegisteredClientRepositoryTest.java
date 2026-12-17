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
import static org.junit.jupiter.api.Assertions.assertSame;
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

    @Test
    @DisplayName("F-005 AC-8 static clients are resolved first and unchanged")
    void staticClientsAreResolvedFirstAndUnchanged() {
        // Arrange
        String url = "https://client.example.org/oauth/client.json";
        org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Client configured = new org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Client();
        configured.setClientId(url);
        configured.setClientAuthenticationMethod("none");
        configured.setAuthorizationGrantTypes(List.of("authorization_code"));
        configured.setRedirectUri("https://static.example.org/callback");
        RegisteredClient staticClient = RegisteredClientMapper.toRegisteredClient(configured, null);
        RegisteredClient other = client("static-2", "static-2", "{noop}s");
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore store =
                Mockito.mock(org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore.class);
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient allowed =
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient(url,
                        List.of("https://mcp.example.org/mcp"), List.of("mcp"));
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient second =
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient("https://second.example.org/client.json",
                        List.of("https://mcp.example.org/mcp"), List.of("mcp"));
        Mockito.when(store.resolve(Mockito.anyString())).thenAnswer(invocation -> java.util.Optional.of(
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentValidator(java.time.Clock.systemUTC())
                        .check(invocation.getArgument(0), java.util.Map.of("client_id", invocation.getArgument(0),
                                "redirect_uris", List.of("http://localhost/callback"))).document()));
        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository cimd =
                new org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository(
                        org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.of(List.of(entry(allowed), entry(second)), null, null), store);
        CompositeRegisteredClientRepository repository = new CompositeRegisteredClientRepository(
                new InMemoryRegisteredClientRepository(List.of(staticClient, other)), List.of(cimd));

        // Act
        RegisteredClient staticById = repository.findByClientId(url);
        RegisteredClient staticByIdentifier = repository.findById(url);
        RegisteredClient otherStatic = repository.findByClientId("static-2");
        RegisteredClient dynamic = repository.findByClientId(second.clientId());
        RegisteredClient dynamicById = repository.findById(org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientMapper.idOf(second.clientId()));

        // Assert
        assertSame(staticClient, staticById, "a static client with the url of an allowed client wins");
        assertSame(staticClient, staticByIdentifier);
        assertEquals(url, staticClient.getId(), "the id of a static client is still its client id");
        assertEquals("https://static.example.org/callback", staticById.getRedirectUris().iterator().next());
        assertSame(other, otherStatic);
        Mockito.verify(store, Mockito.never()).resolve(url);
        assertEquals(second.clientId(), dynamic.getClientId());
        assertEquals(43, dynamic.getId().length());
        assertEquals(dynamic.getId(), dynamicById.getId());
        assertTrue(java.util.stream.Stream.of(staticClient, other).noneMatch(c -> c.getId().equals(dynamic.getId())), "no id is shared");
        // the static source stays first, whatever the order of the further sources
        assertNull(repository.findByClientId("unknown"));
    }

    private static org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Entry entry(
            org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig.AllowedClient allowed) {
        org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Entry entry = new org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config.Entry();
        entry.setClientId(allowed.clientId());
        entry.setResources(allowed.resources());
        entry.setScopes(allowed.scopes());
        return entry;
    }
}
