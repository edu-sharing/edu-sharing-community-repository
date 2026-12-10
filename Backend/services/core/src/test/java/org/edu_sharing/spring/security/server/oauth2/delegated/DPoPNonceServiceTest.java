package org.edu_sharing.spring.security.server.oauth2.delegated;

import org.junit.jupiter.api.Test;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;

import static org.junit.jupiter.api.Assertions.*;

class DPoPNonceServiceTest {

    private static final byte[] KEY = {1, 2, 3, 4};

    @Test
    void acceptsTheNonceOfTheCurrentAndThePreviousWindowButNoOlderOne() {
        // Arrange
        long[] now = {6_000};
        DPoPNonceService underTest = new DPoPNonceService(KEY, () -> now[0]);
        String nonce = underTest.currentNonce();

        // Act
        boolean sameWindow = underTest.isValid(nonce);
        now[0] += DPoPNonceService.WINDOW_SECONDS;
        boolean nextWindow = underTest.isValid(nonce);
        now[0] += DPoPNonceService.WINDOW_SECONDS;
        boolean tooOld = underTest.isValid(nonce);

        // Assert
        assertTrue(sameWindow);
        assertTrue(nextWindow);
        assertFalse(tooOld);
    }

    @Test
    void rejectsNullAndForeignValues() {
        // Arrange
        DPoPNonceService underTest = new DPoPNonceService(KEY, () -> 6_000L);

        // Act
        boolean none = underTest.isValid(null);
        boolean foreign = underTest.isValid("abc");
        boolean otherKey = underTest.isValid(new DPoPNonceService(new byte[]{9}, () -> 6_000L).currentNonce());

        // Assert
        assertFalse(none);
        assertFalse(foreign);
        assertFalse(otherKey);
    }

    @Test
    void theNonceIsEqualOnTwoInstancesWithTheSameKey() throws Exception {
        // Arrange
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPrivateKey privateKey = (RSAPrivateKey) generator.generateKeyPair().getPrivate();
        DPoPNonceService first = new DPoPNonceService(DPoPNonceService.deriveKey(privateKey), () -> 6_030L);
        DPoPNonceService second = new DPoPNonceService(DPoPNonceService.deriveKey(privateKey), () -> 6_059L);

        // Act
        String nonceOfFirst = first.currentNonce();

        // Assert
        assertEquals(nonceOfFirst, second.currentNonce());
        assertTrue(second.isValid(nonceOfFirst));
    }

    @Test
    void theDerivedKeyDoesNotContainThePrivateKey() throws Exception {
        // Arrange
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPrivateKey privateKey = (RSAPrivateKey) generator.generateKeyPair().getPrivate();

        // Act
        byte[] derived = DPoPNonceService.deriveKey(privateKey);

        // Assert
        assertEquals(32, derived.length);
        assertFalse(java.util.Arrays.equals(derived, privateKey.getPrivateExponent().toByteArray()));
    }
}
