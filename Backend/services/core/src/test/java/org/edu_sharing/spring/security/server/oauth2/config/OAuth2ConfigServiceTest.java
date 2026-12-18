package org.edu_sharing.spring.security.server.oauth2.config;

import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigBeanFactory;
import com.typesafe.config.ConfigFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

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

    private static Config oauth2(String hocon) {
        return ConfigFactory.parseString("enabled: true\nclients: []\n" + hocon);
    }

    @Test
    @DisplayName("F-008 AC-16 a configured clientIdMetadataDocuments.refreshTokenMaxAge is ignored and logged as a warning that names publicClientRefreshTokenMaxAge")
    void aConfiguredOldMaximumAgeIsIgnoredAndLoggedAsAWarning() {
        // Arrange
        Config old = oauth2("clientIdMetadataDocuments { entries: [], refreshTokenMaxAge: 1 day }");
        Config current = oauth2("clientIdMetadataDocuments { entries: [] }\npublicClientRefreshTokenMaxAge: 10 days");

        // Act
        List<String> warnings = OAuth2ConfigService.warnAboutIgnoredKeys(old);
        List<String> noWarnings = OAuth2ConfigService.warnAboutIgnoredKeys(current);
        OAuth2Config ignored = ConfigBeanFactory.create(old, OAuth2Config.class);
        OAuth2Config read = ConfigBeanFactory.create(current, OAuth2Config.class);

        // Assert
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("publicClientRefreshTokenMaxAge"));
        assertTrue(warnings.get(0).contains("clientIdMetadataDocuments.refreshTokenMaxAge"));
        assertEquals(List.of(), noWarnings);
        assertEquals(Duration.ofDays(30), ignored.getPublicClientRefreshTokenMaxAge(), "the old key changes nothing");
        assertEquals(Duration.ofDays(10), read.getPublicClientRefreshTokenMaxAge());
    }

    @Test
    @DisplayName("F-008 AC-15 the default maximum age of the reference configuration is 30 days and a client can set its own")
    void theDefaultMaximumAgeOfTheReferenceConfigurationIsThirtyDays() {
        // Arrange
        Config reference = ConfigFactory.parseResources(OAuth2ConfigServiceTest.class.getClassLoader(), "edu-sharing.reference.conf").resolve();
        Config client = ConfigFactory.parseString("clientId: c\nauthorizationGrantTypes: []\nrefreshTokenMaxAge: 90 days");

        // Act
        OAuth2Config defaults = ConfigBeanFactory.create(reference.getConfig(OAuth2ConfigService.CONFIG_PATH), OAuth2Config.class);
        OAuth2Config.Client own = ConfigBeanFactory.create(client, OAuth2Config.Client.class);

        // Assert
        assertEquals(Duration.ofDays(30), defaults.getPublicClientRefreshTokenMaxAge());
        assertFalse(reference.hasPath(OAuth2ConfigService.CONFIG_PATH + ".clientIdMetadataDocuments.refreshTokenMaxAge"), "the old key is gone");
        assertEquals(Duration.ofDays(90), own.getRefreshTokenMaxAge());
        assertNull(new OAuth2Config.Client().getRefreshTokenMaxAge());
    }
}
