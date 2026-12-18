package org.edu_sharing.spring.security.server.oauth2.persistence;

/**
 * An authorization or an authorization consent could not be read, stored or removed (F-008 AC-20). It is deliberately no
 * {@code AuthenticationException}: the {@code ProviderManager} remembers such an exception and tries the next provider, which could answer with
 * a success. This one passes every provider and is translated by {@code StorageFailureFilter}.
 * <p>
 * The message never contains a token.
 */
public class OAuth2StorageException extends RuntimeException {

    public OAuth2StorageException(String message, Throwable cause) {
        super(message, cause);
    }

    public OAuth2StorageException(String message) {
        super(message);
    }
}
