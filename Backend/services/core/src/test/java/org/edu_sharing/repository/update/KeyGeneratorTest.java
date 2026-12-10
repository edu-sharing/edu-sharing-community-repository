package org.edu_sharing.repository.update;

import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class KeyGeneratorTest {

    @TempDir
    Path dir;

    private String newPropertiesFile(String oauth2Key) throws Exception {
        Properties props = new Properties();
        if (oauth2Key != null) {
            props.setProperty(ApplicationInfo.KEY_OAUTH2_PRIVATE_KEY, oauth2Key);
        }
        Path file = dir.resolve("homeApplication.properties.xml");
        try (FileOutputStream out = new FileOutputStream(file.toFile())) {
            props.storeToXML(out, "test");
        }
        return file.toString();
    }

    private String read(String file) throws Exception {
        Properties props = new Properties();
        try (FileInputStream in = new FileInputStream(file)) {
            props.loadFromXML(in);
        }
        return props.getProperty(ApplicationInfo.KEY_OAUTH2_PRIVATE_KEY);
    }

    @Test
    void generatesA2048BitPkcs8KeyWhenTheEntryIsMissing() throws Exception {
        // Arrange
        String file = newPropertiesFile(null);

        // Act
        boolean generated = KeyGenerator.ensureOAuth2PrivateKey(null, file, false);

        // Assert
        assertTrue(generated);
        String stored = read(file);
        RSAPrivateKey key = (RSAPrivateKey) KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(stored)));
        assertTrue(key.getModulus().bitLength() >= 2048);
    }

    @Test
    void generatesWhenTheEntryIsBlank() throws Exception {
        // Arrange
        String file = newPropertiesFile(" ");

        // Act
        boolean generated = KeyGenerator.ensureOAuth2PrivateKey(" ", file, false);

        // Assert
        assertTrue(generated);
        assertFalse(read(file).isBlank());
    }

    @Test
    void keepsAnExistingEntry() throws Exception {
        // Arrange
        String file = newPropertiesFile("existing");

        // Act
        boolean generated = KeyGenerator.ensureOAuth2PrivateKey("existing", file, false);

        // Assert
        assertFalse(generated);
        assertEquals("existing", read(file));
    }

    @Test
    void writesNothingInTestMode() throws Exception {
        // Arrange
        String file = newPropertiesFile(null);

        // Act
        KeyGenerator.ensureOAuth2PrivateKey(null, file, true);

        // Assert
        assertNull(read(file));
    }
}
