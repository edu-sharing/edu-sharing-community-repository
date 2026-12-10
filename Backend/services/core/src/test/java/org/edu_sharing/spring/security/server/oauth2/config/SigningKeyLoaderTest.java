package org.edu_sharing.spring.security.server.oauth2.config;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class SigningKeyLoaderTest {

    @TempDir
    Path dir;

    private static RSAKey generate(String kid) throws Exception {
        RSAKeyGenerator generator = new RSAKeyGenerator(2048);
        return (kid == null ? generator : generator.keyID(kid)).generate();
    }

    @Test
    void loadsAPkcs8PemAndUsesTheThumbprintAsKid() throws Exception {
        // Arrange
        RSAKey key = generate(null);
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(key.toRSAPrivateKey().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        Path file = Files.writeString(dir.resolve("key.pem"), pem);

        // Act
        RSAKey loaded = SigningKeyLoader.load(file);

        // Assert
        assertTrue(loaded.isPrivate());
        assertEquals(key.toRSAPublicKey(), loaded.toRSAPublicKey());
        assertEquals(key.computeThumbprint().toString(), loaded.getKeyID());
    }

    @Test
    void loadsAJwkAndKeepsItsKid() throws Exception {
        // Arrange
        RSAKey key = generate("my-kid");
        Path file = Files.writeString(dir.resolve("key.json"), key.toJSONString());

        // Act
        RSAKey loaded = SigningKeyLoader.load(file);

        // Assert
        assertEquals("my-kid", loaded.getKeyID());
        assertTrue(loaded.isPrivate());
        assertEquals(key.toRSAPrivateKey(), loaded.toRSAPrivateKey());
    }

    @Test
    void usesTheThumbprintAsKidWhenTheJwkHasNone() throws Exception {
        // Arrange
        RSAKey key = generate(null);
        Path file = Files.writeString(dir.resolve("key.json"), key.toJSONString());

        // Act
        RSAKey loaded = SigningKeyLoader.load(file);

        // Assert
        assertEquals(key.computeThumbprint().toString(), loaded.getKeyID());
    }

    @Test
    void refusesWhatIsNotAnRsaPrivateKey() throws Exception {
        // Arrange
        Path publicOnly = Files.writeString(dir.resolve("public.json"), generate("k").toPublicJWK().toJSONString());
        Path pkcs1 = Files.writeString(dir.resolve("pkcs1.pem"), "-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----");
        Path garbage = Files.writeString(dir.resolve("garbage"), "hello");

        // Act
        IllegalStateException publicError = assertThrows(IllegalStateException.class, () -> SigningKeyLoader.load(publicOnly));
        IllegalStateException pkcs1Error = assertThrows(IllegalStateException.class, () -> SigningKeyLoader.load(pkcs1));
        IllegalStateException garbageError = assertThrows(IllegalStateException.class, () -> SigningKeyLoader.load(garbage));

        // Assert
        assertNotNull(publicError);
        assertNotNull(pkcs1Error);
        assertNotNull(garbageError);
    }

    @Test
    void refusesAMissingFile() {
        // Arrange
        Path missing = dir.resolve("missing");

        // Act
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> SigningKeyLoader.load(missing));

        // Assert
        assertTrue(e.getMessage().contains("missing"));
    }
}
