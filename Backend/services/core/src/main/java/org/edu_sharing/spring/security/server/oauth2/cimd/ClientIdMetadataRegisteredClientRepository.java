package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.jwk.JWKSet;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.Optional;

/**
 * The clients of the allow-list of Client ID Metadata Documents (F-005), resolved when they are asked for. Meant as further source of the
 * {@link org.edu_sharing.spring.security.server.oauth2.CompositeRegisteredClientRepository}, behind the static clients, which stay first
 * (AC-8).
 * <p>
 * Only a client id that is exactly an entry of the list is resolved; for any other id nothing is fetched (AC-5), and with an empty list never
 * (AC-3). The list is part of the repository, so a repository built from a changed configuration resolves a removed client no more, whatever
 * the table or the memory holds (AC-42). An unresolvable client is {@code null}, like an unknown one.
 * <p>
 * Read only: the clients are not saved here.
 */
public final class ClientIdMetadataRegisteredClientRepository implements RegisteredClientRepository {

    private final ClientIdMetadataConfig config;
    private final ClientIdMetadataDocumentStore store;

    public ClientIdMetadataRegisteredClientRepository(ClientIdMetadataConfig config, ClientIdMetadataDocumentStore store) {
        this.config = config;
        this.store = store;
    }

    /** Whether any client is allowed; if not, the feature is off (AC-3). */
    public boolean isEnabled() {
        return config.isEnabled();
    }

    /** Whether the client id is exactly an entry of the list (AC-5); nothing is fetched. */
    public boolean isListed(String clientId) {
        return config.findByClientId(clientId).isPresent();
    }

    @Override
    public void save(RegisteredClient registeredClient) {
        throw new UnsupportedOperationException("the clients of the client id metadata documents are read from their documents");
    }

    @Override
    public RegisteredClient findById(String id) {
        return config.findById(id).flatMap(this::resolve).orElse(null);
    }

    @Override
    public RegisteredClient findByClientId(String clientId) {
        return config.findByClientId(clientId).flatMap(this::resolve).orElse(null);
    }

    private Optional<RegisteredClient> resolve(ClientIdMetadataConfig.AllowedClient allowed) {
        return store.resolve(allowed.clientId()).map(document -> ClientIdMetadataRegisteredClientMapper.toRegisteredClient(allowed, document));
    }

    /**
     * The document of an allowed client, with the keys of its {@code jwks_uri} fetched safely (AC-26); empty if the client is not allowed or
     * cannot be resolved.
     */
    public Optional<ClientIdMetadataDocument> findDocument(String clientId) {
        return config.findByClientId(clientId).flatMap(allowed -> store.resolve(allowed.clientId()));
    }

    /**
     * The public keys the client proves itself with at the token endpoint ({@code private_key_jwt}): the embedded {@code jwks} or the key set
     * of the {@code jwks_uri}. Empty if the client cannot be resolved or has no keys (for the moment).
     */
    public Optional<JWKSet> findJwkSet(String clientId) {
        return findDocument(clientId).map(ClientIdMetadataDocument::jwks);
    }
}
