package org.edu_sharing.spring.security.server.oauth2.delegated;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.util.Base64;
import java.util.function.LongSupplier;

/**
 * The server provided nonce of DPoP (RFC 9449 section 8/9) for the resource side. It is stateless, so every node of a cluster computes the
 * same value without sharing anything but a key: {@code nonce = base64url(HMAC-SHA256(key, window))} where the window is the Unix time divided
 * by {@link #WINDOW_SECONDS}. The current and the previous window are valid, so a client that fetched the nonce just before the window
 * ended still gets through.
 * <p>
 * The HMAC key is derived from the shared signing key (see {@link #deriveKey}), which is the same on all nodes.
 */
public class DPoPNonceService {

    public static final long WINDOW_SECONDS = 60;

    private static final String HMAC = "HmacSHA256";
    private static final byte[] LABEL = "edu-sharing/dpop-nonce/v1".getBytes(StandardCharsets.UTF_8);

    private final byte[] hmacKey;
    private final LongSupplier epochSeconds;

    public DPoPNonceService(byte[] hmacKey) {
        this(hmacKey, () -> System.currentTimeMillis() / 1000);
    }

    public DPoPNonceService(byte[] hmacKey, LongSupplier epochSeconds) {
        this.hmacKey = hmacKey.clone();
        this.epochSeconds = epochSeconds;
    }

    /**
     * Derives the HMAC key from a private key without exposing it: the key material (modulus and private exponent) is hashed, and that hash keys
     * an HMAC over a fixed label. The result cannot be turned back into the private key.
     */
    public static byte[] deriveKey(RSAPrivateKey key) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(key.getModulus().toByteArray());
            digest.update((byte) 0);
            digest.update(key.getPrivateExponent().toByteArray());
            return hmac(digest.digest(), LABEL);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("could not derive the DPoP nonce key", e);
        }
    }

    /** The nonce of the current window. */
    public String currentNonce() {
        return nonce(window());
    }

    /** Whether the nonce is the one of the current or the previous window. */
    public boolean isValid(String nonce) {
        if (nonce == null) {
            return false;
        }
        byte[] candidate = nonce.getBytes(StandardCharsets.UTF_8);
        long window = window();
        // both are evaluated, to not leak which one matched
        boolean current = MessageDigest.isEqual(candidate, nonce(window).getBytes(StandardCharsets.UTF_8));
        boolean previous = MessageDigest.isEqual(candidate, nonce(window - 1).getBytes(StandardCharsets.UTF_8));
        return current | previous;
    }

    private long window() {
        return epochSeconds.getAsLong() / WINDOW_SECONDS;
    }

    private String nonce(long window) {
        try {
            byte[] data = ByteBuffer.allocate(Long.BYTES).putLong(window).array();
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(hmacKey, data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(HMAC);
        mac.init(new SecretKeySpec(key, HMAC));
        return mac.doFinal(data);
    }
}
