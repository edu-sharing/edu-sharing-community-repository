package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * The client repository of the authorization server as it is made of its sources: the clients of the configuration and, behind them, the
 * clients of the Client ID Metadata Documents (F-005). It is the declared type of the repository bean, so that a caller that must not reach
 * the further sources (the REST audience check, F-005 AC-48) or that needs to know about one (the authorization server metadata, F-005 AC-56)
 * can ask the bean, which is a scoped proxy that implements this interface.
 */
public interface ClientSources extends RegisteredClientRepository {

    /** The clients of the configuration only; looking one up never makes an outbound request. */
    RegisteredClientRepository staticClients();

    /** Whether a static client authenticates with {@code none} (F-008 AC-38). */
    default boolean hasStaticPublicClient() {
        return false;
    }

    /** The source of the Client ID Metadata Documents, null if there is none. */
    ClientIdMetadataRegisteredClientRepository clientIdMetadataClients();
}
