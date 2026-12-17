package org.edu_sharing.spring.security.server.oauth2.cimd;

/**
 * The memory of an authorization service for the refresh token it rotated last (F-005 AC-51): it knows the SHA-256 hash of the previous
 * refresh token of an authorization, so that the presentation of that token can be recognised as the reuse of a rotated token.
 */
public interface RotatedRefreshTokens {

    /**
     * If the refresh token is the one an authorization of the client has rotated last, removes that authorization and the authorizations
     * exchanged from it (F-002 AC-34, AC-35).
     *
     * @param registeredClientId the id of the client that presents the token
     * @return whether an authorization was revoked
     */
    boolean revokeIfRotated(String refreshToken, String registeredClientId);
}
