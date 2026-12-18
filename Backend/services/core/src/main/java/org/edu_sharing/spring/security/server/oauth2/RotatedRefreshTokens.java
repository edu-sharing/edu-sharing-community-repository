package org.edu_sharing.spring.security.server.oauth2;

/**
 * The memory of an authorization service for the refresh tokens it rotated (F-008 AC-12): it knows the SHA-256 hash of every refresh token that
 * was rotated out of an authorization of a public client, so that the presentation of such a token can be recognised as a reuse.
 */
public interface RotatedRefreshTokens {

    /**
     * If the refresh token was rotated out of an authorization of the client, removes that authorization with its rotated hashes and the
     * authorizations exchanged from it (F-002 AC-34, AC-35), in a transaction of its own (F-008 AC-13, AC-47).
     *
     * @param registeredClientId the id of the client that presents the token; a token rotated out of the authorization of another client
     *                           revokes nothing
     * @return whether an authorization was revoked
     */
    boolean revokeIfRotated(String refreshToken, String registeredClientId);
}
