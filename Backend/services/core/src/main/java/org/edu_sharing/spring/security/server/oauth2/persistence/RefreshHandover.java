package org.edu_sharing.spring.security.server.oauth2.persistence;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * What the token endpoint hands to the storage service around the call of a provider, bound to the thread (F-008 AC-12, AC-17, AC-56): Spring only
 * calls {@code save(authorization)}, which knows neither the refresh token the request presented nor the method the client authenticated with.
 * The refresh guard sets both before it calls the provider and clears them in {@code finally}.
 */
public final class RefreshHandover {

    /**
     * @param refreshTokenHash           the SHA-256 of the {@code refresh_token} parameter of a refresh request; null for the code and device code grant
     * @param clientAuthenticationMethod the value of the method the client authenticated with, e.g. {@code none}
     */
    public record Handover(String refreshTokenHash, String clientAuthenticationMethod) {
    }

    private static final ThreadLocal<Handover> CURRENT = new ThreadLocal<>();

    private RefreshHandover() {
    }

    /** Runs the call with the hand-over set and clears it afterwards, whatever the call does. */
    public static <T> T around(String refreshTokenHash, String clientAuthenticationMethod, Supplier<T> call) {
        Handover previous = CURRENT.get();
        CURRENT.set(new Handover(refreshTokenHash, clientAuthenticationMethod));
        try {
            return call.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** The hand-over of the running call, or null outside of one. */
    static Handover current() {
        return CURRENT.get();
    }

    /** The lower case hex of the SHA-256 of the token. */
    public static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
