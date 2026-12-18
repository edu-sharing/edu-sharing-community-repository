package org.edu_sharing.spring.security.server.oauth2.persistence;

/**
 * The hash of the refresh token a refresh request presented is already stored as rotated (F-008 AC-13): the token was used before, or a
 * concurrent request with the same token won. The signal of a primary key conflict, raised without the database exception as cause, so that
 * the transaction helper does not retry it. The refresh guard turns it into the revocation of the authorization and {@code invalid_grant}.
 */
public class RotatedRefreshTokenReuseException extends RuntimeException {

    public RotatedRefreshTokenReuseException() {
        super("the refresh token was already rotated", null, false, false);
    }
}
