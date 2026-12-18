package org.edu_sharing.spring.security.server.oauth2;

import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.ArrayList;
import java.util.List;

/**
 * Looks a client up in a list of repositories, in order: the clients of the configuration come first, further sources (Client ID Metadata
 * Documents, later) are consulted only for a client the earlier ones do not know. So a configured client can never be shadowed by a
 * dynamically discovered one.
 * <p>
 * Read only: the clients are not saved here. The one exception is a save of a client that one of the repositories already knows: Spring's
 * {@code ClientSecretAuthenticationProvider} saves the client again whenever the password encoder reports that the stored secret should be
 * upgraded (always the case for a {@code {noop}} secret, the documented format), and that must not fail the token request. Such a save is
 * ignored; the secret stays as configured. Saving an unknown client is still refused.
 */
@Slf4j
public final class CompositeRegisteredClientRepository implements ClientSources {

    private final RegisteredClientRepository staticClients;
    private final List<RegisteredClientRepository> delegates;
    private final boolean staticPublicClient;

    /**
     * @param staticClients the clients of the configuration
     * @param furtherSources consulted after the static clients, in order; may be empty
     */
    public CompositeRegisteredClientRepository(RegisteredClientRepository staticClients, List<RegisteredClientRepository> furtherSources) {
        this(staticClients, furtherSources, false);
    }

    /**
     * @param staticPublicClient whether one of the static clients authenticates with {@code none} (F-008 AC-38)
     */
    public CompositeRegisteredClientRepository(RegisteredClientRepository staticClients, List<RegisteredClientRepository> furtherSources,
                                               boolean staticPublicClient) {
        this.staticPublicClient = staticPublicClient;
        this.staticClients = staticClients;
        List<RegisteredClientRepository> all = new ArrayList<>();
        all.add(staticClients);
        all.addAll(furtherSources);
        this.delegates = List.copyOf(all);
    }

    @Override
    public RegisteredClientRepository staticClients() {
        return staticClients;
    }

    @Override
    public boolean hasStaticPublicClient() {
        return staticPublicClient;
    }

    @Override
    public ClientIdMetadataRegisteredClientRepository clientIdMetadataClients() {
        return delegates.stream().filter(ClientIdMetadataRegisteredClientRepository.class::isInstance)
                .map(ClientIdMetadataRegisteredClientRepository.class::cast).findFirst().orElse(null);
    }

    @Override
    public void save(RegisteredClient registeredClient) {
        if (findById(registeredClient.getId()) != null || findByClientId(registeredClient.getClientId()) != null) {
            log.debug("ignoring the save of oauth2 client {}: it is read from the configuration, the secret stays as configured",
                    registeredClient.getClientId());
            return;
        }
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
