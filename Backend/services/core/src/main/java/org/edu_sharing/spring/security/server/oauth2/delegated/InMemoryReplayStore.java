package org.edu_sharing.spring.security.server.oauth2.delegated;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * A {@link ReplayStore} in the memory of this JVM, with expiry. Only suitable for a single node (local development): in a cluster
 * a replay on another node would not be seen.
 */
public class InMemoryReplayStore implements ReplayStore {

    private static final long PURGE_INTERVAL_MILLIS = 60_000;

    private final Map<String, Long> expiryByKey = new ConcurrentHashMap<>();
    private final LongSupplier currentTimeMillis;
    private volatile long lastPurge;

    public InMemoryReplayStore() {
        this(System::currentTimeMillis);
    }

    public InMemoryReplayStore(LongSupplier currentTimeMillis) {
        this.currentTimeMillis = currentTimeMillis;
        this.lastPurge = currentTimeMillis.getAsLong();
    }

    @Override
    public boolean markUsed(String namespace, String id, Duration ttl) {
        long now = currentTimeMillis.getAsLong();
        purgeIfDue(now);
        long expiry = now + Math.max(ttl.toMillis(), 1);
        boolean[] first = {false};
        expiryByKey.compute(namespace + ":" + id, (key, current) -> {
            if (current == null || current <= now) {
                first[0] = true;
                return expiry;
            }
            return current;
        });
        return first[0];
    }

    private void purgeIfDue(long now) {
        if (now - lastPurge < PURGE_INTERVAL_MILLIS) {
            return;
        }
        lastPurge = now;
        expiryByKey.values().removeIf(expiry -> expiry <= now);
    }
}
