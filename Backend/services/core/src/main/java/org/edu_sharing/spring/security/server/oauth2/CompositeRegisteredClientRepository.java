package org.edu_sharing.spring.security.server.oauth2;

import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * Looks a client up in a list of repositories, in order: the clients of the configuration come first, further sources (Client ID Metadata
 * Documents, later) are consulted only for a client the earlier ones do not know. So a configured client can never be shadowed by a
 * dynamically discovered one.
 * <p>
 * Read only: the clients are not saved here.
 */
public final class CompositeRegisteredClientRepository implements RegisteredClientRepository {

    private final List<RegisteredClientRepository> delegates;

    /**
     * @param staticClients the clients of the configuration
     * @param furtherSources consulted after the static clients, in order; may be empty
     */
    public CompositeRegisteredClientRepository(RegisteredClientRepository staticClients, List<RegisteredClientRepository> furtherSources) {
        List<RegisteredClientRepository> all = new ArrayList<>();
        all.add(staticClients);
        all.addAll(furtherSources);
        this.delegates = List.copyOf(all);
    }

    @Override
    public void save(RegisteredClient registeredClient) {
        throw new UnsupportedOperationException("the oauth2 clients of this repository are read from the configuration");
    }

    @Override
    public RegisteredClient findById(String id) {
        for (RegisteredClientRepository delegate : delegates) {
            RegisteredClient client = delegate.findById(id);
            if (client != null) {
                return client;
            }
        }
        return null;
    }

    @Override
    public RegisteredClient findByClientId(String clientId) {
        for (RegisteredClientRepository delegate : delegates) {
            RegisteredClient client = delegate.findByClientId(clientId);
            if (client != null) {
                return client;
            }
        }
        return null;
    }
}
