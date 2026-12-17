package org.edu_sharing.spring.security.server.oauth2.cimd;

import ch.qos.logback.classic.Level;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.Curve;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientIdMetadataDocumentValidatorTest {

    private static final String CLIENT_ID = "https://client.example.org/oauth/client.json";

    private final TestClock clock = new TestClock();
    private final ClientIdMetadataDocumentValidator validator = new ClientIdMetadataDocumentValidator(clock);

    private static Map<String, Object> document() {
        Map<String, Object> document = new HashMap<>();
        document.put("client_id", CLIENT_ID);
        document.put("client_name", "Example Assistant");
        document.put("redirect_uris", List.of("https://client.example.org/callback"));
        return document;
    }

    private ClientIdMetadataDocumentValidator.Result validate(Map<String, Object> document) {
        return validator.check(CLIENT_ID, document);
    }

    @Test
    @DisplayName("F-005 AC-20 rejects a document that breaks a rule and logs the reason once a minute")
    void rejectsADocumentThatBreaksARuleAndLogsTheReasonOnceAMinute() {
        // Arrange
        Map<String, Object> otherClientId = document();
        otherClientId.put("client_id", CLIENT_ID + "/");
        Map<String, Object> withSecret = document();
        withSecret.put("client_secret", "synthetic");
        Map<String, Object> withSecretExpiry = document();
        withSecretExpiry.put("client_secret_expires_at", 0L);
        Map<String, Object> bothKeys = document();
        bothKeys.put("token_endpoint_auth_method", "private_key_jwt");
        bothKeys.put("jwks", Map.of("keys", List.of()));
        bothKeys.put("jwks_uri", "https://client.example.org/jwks");
        Map<String, Object> noRedirects = document();
        noRedirects.put("redirect_uris", List.of());
        Map<String, Object> missingRedirects = document();
        missingRedirects.remove("redirect_uris");
        Map<String, Object> noGrant = document();
        noGrant.put("grant_types", List.of("client_credentials", "implicit"));
        Map<String, Object> noMethod = document();
        noMethod.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic"));
        Map<String, Object> valid = document();
        valid.put("grant_types", List.of("authorization_code", "refresh_token", "client_credentials"));

        // Act
        List<ClientIdMetadataDocumentValidator.Result> rejected = List.of(validate(otherClientId), validate(withSecret),
                validate(withSecretExpiry), validate(bothKeys), validate(noRedirects), validate(missingRedirects), validate(noGrant),
                validate(noMethod));
        ClientIdMetadataDocumentValidator.Result accepted = validate(valid);

        // Assert
        rejected.forEach(result -> {
            assertFalse(result.isValid());
            assertNotNull(result.rejection());
        });
        assertTrue(accepted.isValid());
        assertEquals(Set.of("authorization_code", "refresh_token"), accepted.document().grantTypes(), "the intersection only");
        // an absent grant_types counts as authorization_code
        assertEquals(Set.of("authorization_code"), validate(document()).document().grantTypes());
    }

    @Test
    @DisplayName("F-005 AC-20 rejects a document that breaks a rule and logs the reason once a minute")
    void logsARejectionAtInfoOncePerClientIdAndMinute() {
        // Arrange
        Map<String, Object> broken = document();
        broken.put("client_secret", "synthetic");
        try (LogCapture log = new LogCapture(ClientIdMetadataDocumentValidator.class)) {

            // Act
            validator.validate(CLIENT_ID, broken);
            validator.validate(CLIENT_ID, broken);
            clock.advance(Duration.ofSeconds(59));
            validator.validate(CLIENT_ID, broken);
            int withinTheMinute = log.messages(Level.INFO).size();
            validator.validate("https://other.example.org/c.json", broken);
            clock.advance(Duration.ofSeconds(2));
            validator.validate(CLIENT_ID, broken);

            // Assert
            assertEquals(1, withinTheMinute);
            List<String> messages = log.messages(Level.INFO);
            assertEquals(3, messages.size(), "one more for the other client id and one after the minute");
            assertTrue(messages.get(0).contains(CLIENT_ID));
            assertTrue(messages.get(0).contains("client secret"), "the reason is logged");
        }
    }

    @Test
    @DisplayName("F-005 AC-21 accepts only https redirects of the client host and loopback redirects")
    void acceptsOnlyHttpsRedirectsOfTheClientHostAndLoopbackRedirects() {
        // Arrange
        List<List<String>> accepted = List.of(
                List.of("https://client.example.org/callback"),
                List.of("https://CLIENT.example.org/a/b?x=1"),
                List.of("http://127.0.0.1/callback"),
                List.of("http://[::1]/callback"),
                List.of("http://localhost/callback"),
                List.of("http://localhost/callback", "http://127.0.0.1/callback", "https://client.example.org/cb"));
        List<String> rejected = List.of(
                "http://client.example.org/callback",
                "https://evil.example.org/callback",
                "https://client.example.org.evil.org/callback",
                "https://sub.client.example.org/callback",
                "http://example.org/callback",
                "http://127.0.0.2/callback",
                "http://localhost.evil.org/callback",
                "https://localhost/callback",
                "myapp://callback",
                "https://client.example.org/callback#fragment",
                "https://user@client.example.org/callback",
                "https://client.example.org/*",
                "/relative");

        // Act / Assert
        for (List<String> uris : accepted) {
            Map<String, Object> document = document();
            document.put("redirect_uris", uris);
            assertTrue(validate(document).isValid(), uris.toString());
        }
        for (String uri : rejected) {
            Map<String, Object> document = document();
            document.put("redirect_uris", List.of("https://client.example.org/callback", uri));
            assertFalse(validate(document).isValid(), uri);
        }
    }

    @Test
    @DisplayName("F-005 AC-23 stores the client name in full and sanitises it on output")
    void storesTheClientNameInFullAndSanitisesItOnOutput() {
        // Arrange
        String name = "Assistant\u0000 \n\r\t\u001b[31m" + "x".repeat(200) + "‮";
        Map<String, Object> document = document();
        document.put("client_name", name);

        // Act
        ClientIdMetadataDocument result = validate(document).document();

        // Assert
        assertEquals(name, result.clientName());
        String shown = result.displayName();
        assertEquals(100, shown.length());
        assertTrue(shown.startsWith("Assistant [31mxxx"), shown);
        assertTrue(shown.chars().noneMatch(Character::isISOControl));
        assertFalse(shown.contains("‮"));
        assertNull(ClientIdMetadataDocument.displayName(null));
        assertEquals("short", ClientIdMetadataDocument.displayName("short"));
    }

    @Test
    @DisplayName("F-005 AC-24 resolves the authentication method from both fields")
    void resolvesTheAuthenticationMethodFromBothFields() {
        // Arrange
        Map<String, Object> keys = Map.of("keys", List.of(publicKey().toJSONObject()));

        // Act / Assert
        // neither field: none
        assertEquals(Set.of(ClientAuthenticationMethod.NONE), validate(document()).document().authenticationMethods());

        // the single method
        Map<String, Object> none = document();
        none.put("token_endpoint_auth_method", "none");
        assertEquals(Set.of(ClientAuthenticationMethod.NONE), validate(none).document().authenticationMethods());

        // a shared secret as token_endpoint_auth_method rejects the document
        for (String method : List.of("client_secret_basic", "client_secret_post", "client_secret_jwt")) {
            Map<String, Object> secret = document();
            secret.put("token_endpoint_auth_method", method);
            secret.put("token_endpoint_auth_methods_supported", List.of("none"));
            assertFalse(validate(secret).isValid(), method);
        }

        // shared secrets in the supported list are ignored
        Map<String, Object> supported = document();
        supported.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "none", "client_secret_post"));
        assertEquals(Set.of(ClientAuthenticationMethod.NONE), validate(supported).document().authenticationMethods());

        // both fields together, as ChatGPT announces them
        Map<String, Object> both = document();
        both.put("token_endpoint_auth_method", "private_key_jwt");
        both.put("token_endpoint_auth_methods_supported", List.of("none", "private_key_jwt"));
        both.put("jwks", keys);
        assertEquals(Set.of(ClientAuthenticationMethod.NONE, ClientAuthenticationMethod.PRIVATE_KEY_JWT),
                validate(both).document().authenticationMethods());

        // nothing that is allowed remains
        Map<String, Object> onlySecrets = document();
        onlySecrets.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_jwt"));
        assertFalse(validate(onlySecrets).isValid());
        Map<String, Object> other = document();
        other.put("token_endpoint_auth_method", "tls_client_auth");
        assertFalse(validate(other).isValid());
        Map<String, Object> notAString = document();
        notAString.put("token_endpoint_auth_method", 5L);
        assertFalse(validate(notAString).isValid());
    }

    @Test
    @DisplayName("F-005 AC-25 private_key_jwt needs jwks or jwks_uri")
    void privateKeyJwtNeedsJwksOrJwksUri() {
        // Arrange
        Map<String, Object> without = document();
        without.put("token_endpoint_auth_method", "private_key_jwt");
        Map<String, Object> withJwks = document();
        withJwks.put("token_endpoint_auth_method", "private_key_jwt");
        withJwks.put("jwks", Map.of("keys", List.of(publicKey().toJSONObject())));
        Map<String, Object> withUri = document();
        withUri.put("token_endpoint_auth_method", "private_key_jwt");
        withUri.put("jwks_uri", "https://client.example.org/.well-known/jwks.json");
        Map<String, Object> supportedOnly = document();
        supportedOnly.put("token_endpoint_auth_methods_supported", List.of("none", "private_key_jwt"));

        // Act / Assert
        assertFalse(validate(without).isValid());
        assertFalse(validate(supportedOnly).isValid(), "allowing it in the supported list is enough");
        assertTrue(validate(withJwks).isValid());
        assertNotNull(validate(withJwks).document().jwks());
        assertTrue(validate(withUri).isValid());
        assertEquals("https://client.example.org/.well-known/jwks.json", validate(withUri).document().jwksUri());
        // a key set that is not a key set, or holds a private key, is no embedded jwks
        Map<String, Object> garbage = document();
        garbage.put("token_endpoint_auth_method", "private_key_jwt");
        garbage.put("jwks", Map.of("keys", "nope"));
        assertFalse(validate(garbage).isValid());
    }

    static ECKey publicKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("k1").generate().toPublicJWK();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
