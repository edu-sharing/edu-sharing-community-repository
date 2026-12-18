package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.edu_sharing.spring.security.server.oauth2.PublicClientRefreshTokenGenerator;
import org.edu_sharing.spring.security.server.oauth2.RedirectUriPatternValidator;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientIdMetadataRegisteredClientMapperTest {

    private static final String CLIENT_ID = "https://client.example.org/oauth/client.json";
    private static final ClientIdMetadataConfig.AllowedClient ENTRY = new ClientIdMetadataConfig.AllowedClient(CLIENT_ID,
            List.of("https://mcp.example.org/mcp"), List.of("mcp", "mcp:write"));

    private static Map<String, Object> document() {
        Map<String, Object> document = new HashMap<>();
        document.put("client_id", CLIENT_ID);
        document.put("client_name", "Example Assistant\u0007");
        document.put("redirect_uris", List.of("https://client.example.org/callback", "http://localhost/callback", "http://127.0.0.1/callback",
                "http://[::1]/callback"));
        document.put("grant_types", List.of("authorization_code", "refresh_token"));
        // the operator decides what the client may get: these two are not read
        document.put("scope", "admin everything");
        document.put("resource", "https://evil.example.org/");
        return document;
    }

    private static RegisteredClient mapped(Map<String, Object> json) {
        ClientIdMetadataDocument document = new ClientIdMetadataDocumentValidator(new TestClock()).check(CLIENT_ID, json).document();
        return ClientIdMetadataRegisteredClientMapper.toRegisteredClient(ENTRY, document);
    }

    @Test
    @DisplayName("F-005 AC-6 the id is the base64url sha256 of the client id")
    void theIdIsTheBase64UrlSha256OfTheClientId() throws Exception {
        // Arrange
        String expected = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(CLIENT_ID.getBytes(StandardCharsets.UTF_8)));

        // Act
        RegisteredClient first = mapped(document());
        RegisteredClient second = mapped(document());

        // Assert
        assertEquals(CLIENT_ID, first.getClientId());
        assertEquals(expected, first.getId());
        assertEquals(43, first.getId().length());
        assertFalse(first.getId().contains("="));
        assertEquals(first.getId(), second.getId(), "the same on every node");
        // a fixed vector, so that the id stays the same after a restart and an upgrade
        assertEquals("Vp6nHsU7W05bG9khQjVfm1BMqYwoYGuMs9Fr7RRXovc",
                ClientIdMetadataRegisteredClientMapper.idOf("https://claude.ai/oauth/claude-code-client-metadata"));
    }

    @Test
    @DisplayName("F-005 AC-33 requires authorization consent for an allowed client")
    void requiresAuthorizationConsentForAnAllowedClient() {
        // Arrange / Act
        RegisteredClient client = mapped(document());

        // Assert
        assertTrue(client.getClientSettings().isRequireAuthorizationConsent());
        assertTrue(client.getClientSettings().isRequireProofKey());
    }

    @Test
    @DisplayName("the client takes resources and scopes from the entry and the rest from the document")
    void theClientTakesResourcesAndScopesFromTheEntryAndTheRestFromTheDocument() {
        // Arrange / Act
        RegisteredClient client = mapped(document());

        // Assert
        assertEquals(List.of("https://mcp.example.org/mcp"), ResourceBinding.resources(client));
        assertEquals(Set.of("mcp", "mcp:write"), client.getScopes());
        assertEquals(Set.of(ClientAuthenticationMethod.NONE), client.getClientAuthenticationMethods());
        assertEquals(Set.of(AuthorizationGrantType.AUTHORIZATION_CODE, AuthorizationGrantType.REFRESH_TOKEN), client.getAuthorizationGrantTypes());
        assertNull(client.getClientSecret());
        assertTrue(ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(client));
        assertEquals(Boolean.TRUE, client.getClientSettings().getSetting(PublicClientRefreshTokenGenerator.SETTING_FORCE_REFRESH_TOKEN));
        assertFalse(client.getTokenSettings().isReuseRefreshTokens());
        // the name in full, and for output without control characters
        assertEquals("Example Assistant\u0007", ClientIdMetadataRegisteredClientMapper.clientName(client));
        assertEquals("Example Assistant", ClientIdMetadataRegisteredClientMapper.clientNameForDisplay(client));
        // the redirect uris as they are, loopback ones also as pattern with any port
        assertEquals(Set.of("https://client.example.org/callback", "http://localhost/callback", "http://127.0.0.1/callback", "http://[::1]/callback"),
                client.getRedirectUris());
        assertEquals(List.of("http://localhost:*/callback", "http://127.0.0.1:*/callback", "http://[::1]:*/callback"),
                RedirectUriPatternValidator.getRedirectUriPatterns(client));
    }

    @Test
    @DisplayName("a document without the refresh_token grant gets no refresh token")
    void aDocumentWithoutRefreshTokenGrantGetsNoRefreshToken() {
        // Arrange
        Map<String, Object> json = document();
        json.put("grant_types", List.of("authorization_code"));

        // Act
        RegisteredClient client = mapped(json);

        // Assert
        assertEquals(Set.of(AuthorizationGrantType.AUTHORIZATION_CODE), client.getAuthorizationGrantTypes());
        assertNull(client.getClientSettings().getSetting(PublicClientRefreshTokenGenerator.SETTING_FORCE_REFRESH_TOKEN));
    }
}
