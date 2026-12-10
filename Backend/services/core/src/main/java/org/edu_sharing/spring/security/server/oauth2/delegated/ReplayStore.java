package org.edu_sharing.spring.security.server.oauth2.delegated;

import java.time.Duration;

/**
 * Remembers identifiers (a {@code jti}) that were already used, so that a signed token or proof is accepted only once.
 * <p>
 * The store must be shared by all nodes of a cluster, otherwise a replay is only caught by the node that saw the first use
 * (see {@link ReplayStoreFactory}).
 */
public interface ReplayStore extends AutoCloseable {

    /**
     * Marks an identifier as used.
     *
     * @param namespace separates the users of the store ({@code launch}, {@code dpop}, ...)
     * @param id        the identifier, e.g. the {@code jti} claim
     * @param ttl       how long the identifier is remembered; must cover the time in which the token or proof is still valid
     * @return true only the first time the identifier is marked within its lifetime. If the store cannot tell (backend failure) the answer is false:
     * the caller treats the identifier as replayed (fail closed).
     */
    boolean markUsed(String namespace, String id, Duration ttl);

    @Override
    default void close() {
    }
}
