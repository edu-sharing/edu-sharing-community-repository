package org.edu_sharing.spring.security.server.oauth2.delegated;

/**
 * A launch token (see {@code ConnectorLaunchSigner}) that is not accepted for the token exchange.
 */
public class LaunchTokenException extends Exception {

    public LaunchTokenException(String message) {
        super(message);
    }
}
