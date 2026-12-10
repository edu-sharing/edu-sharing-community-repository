package org.edu_sharing.spring.security.server.oauth2.config;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class OAuth2ConfigServiceTest {

    @Test
    void buildsTheJwkFromTheStoredPrivateKeyWithTheThumbprintAsKid() throws Exception {
        // Arrange
        RSAKey original = new RSAKeyGenerator(2048).generate();
        String stored = Base64.getEncoder().encodeToString(original.toRSAPrivateKey().getEncoded());

        // Act
        RSAKey loaded = OAuth2ConfigService.toRsaKey(stored);

        // Assert
        assertTrue(loaded.isPrivate());
        assertEquals(original.toRSAPublicKey(), loaded.toRSAPublicKey());
        assertEquals(original.computeThumbprint().toString(), loaded.getKeyID());
    }

    @Test
    void theSameStoredKeyGivesTheSameJwkOnEveryNode() throws Exception {
        // Arrange
        String stored = Base64.getEncoder().encodeToString(new RSAKeyGenerator(2048).generate().toRSAPrivateKey().getEncoded());

        // Act
        RSAKey first = OAuth2ConfigService.toRsaKey(stored);
        RSAKey second = OAuth2ConfigService.toRsaKey(stored);

        // Assert
        assertEquals(first.getKeyID(), second.getKeyID());
        assertEquals(first.toRSAPrivateKey(), second.toRSAPrivateKey());
    }

    @Test
    void failsClearlyWhenTheKeyIsMissing() {
        // Arrange / Act / Assert
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> OAuth2ConfigService.toRsaKey(null));
        assertTrue(e.getMessage().contains("oauth2_private_key"));
        assertThrows(IllegalStateException.class, () -> OAuth2ConfigService.toRsaKey("  "));
    }
}
