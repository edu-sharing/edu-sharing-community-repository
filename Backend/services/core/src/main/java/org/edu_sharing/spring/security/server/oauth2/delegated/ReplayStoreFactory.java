package org.edu_sharing.spring.security.server.oauth2.delegated;

import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/**
 * Chooses the {@link ReplayStore} by {@code security.authentication.oauth2.replayStore} (F-008 AC-27 to AC-32): {@code redis} is Redis,
 * {@code memory} the memory of this JVM, and {@code auto} (default) is Redis when the deployment has configured it for the sessions
 * ({@code conf/redisson.yaml}); without it the memory, but not in a cluster (the primary cache manager is not the local one of the core): there
 * the repository does not start, because replay protection that only one node sees is no protection.
 * <p>
 * This class must not refer to Redisson (see {@link RedisReplayStore}).
 */
@Slf4j
public final class ReplayStoreFactory {

    private ReplayStoreFactory() {
    }

    /** The file the Redis connection of the Tomcat sessions is configured in, or null if this JVM is no Tomcat. */
    public static File defaultRedissonConfig() {
        String base = System.getProperty("catalina.base", System.getProperty("catalina.home"));
        return base == null ? null : new File(new File(base, "conf"), "redisson.yaml");
    }

    /** The configuration key of the choice, for messages. */
    static final String KEY = "security.authentication.oauth2.replayStore";

    /** Creates the Redis store; kept apart so that tests need no Redis. */
    @FunctionalInterface
    interface RedisStoreFactory {
        ReplayStore create(File redissonConfig) throws IOException;
    }

    /**
     * Without a choice: {@code auto} outside a cluster.
     *
     * @param redissonConfig the Redisson configuration; may be null or missing, then the store is in memory
     */
    public static ReplayStore create(File redissonConfig) {
        return create(redissonConfig, "auto", false);
    }

    /**
     * @param redissonConfig the Redisson configuration; may be null or missing
     * @param mode           {@code auto}, {@code redis} or {@code memory} (case-insensitive; null is {@code auto})
     * @param cluster        whether the primary cache manager is a clustered one (not the local one of the core)
     * @throws IllegalStateException if the choice cannot be met or is unknown: the repository must not start with replay protection that is
     *                               weaker than the configuration says
     */
    public static ReplayStore create(File redissonConfig, String mode, boolean cluster) {
        // a lambda, not a method reference: Redisson is loaded only when Redis is chosen
        return create(redissonConfig, mode, cluster, file -> new RedisReplayStore(file));
    }

    static ReplayStore create(File redissonConfig, String mode, boolean cluster, RedisStoreFactory redis) {
        String choice = mode == null || mode.isBlank() ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
        String fileName = redissonConfig == null ? "conf/redisson.yaml" : redissonConfig.getPath();
        boolean present = redissonConfig != null && redissonConfig.isFile();
        switch (choice) {
            case "memory":
                return memory("replayStore is memory");
            case "redis":
                if (!present) {
                    throw new IllegalStateException(KEY + " is redis, but the Redis configuration " + fileName + " is missing");
                }
                return redis(redissonConfig, redis);
            case "auto":
                if (present) {
                    return redis(redissonConfig, redis);
                }
                if (cluster) {
                    throw new IllegalStateException("the repository runs with a cluster cache manager and " + KEY + " is auto, but the Redis configuration "
                            + fileName + " is missing: configure Redis, or set " + KEY + " to memory if there is only one node");
                }
                return memory("no Redis configuration found (" + fileName + ")");
            default:
                throw new IllegalStateException(KEY + " must be auto, redis or memory, not '" + mode + "'");
        }
    }

    private static ReplayStore memory(String reason) {
        log.warn("{}: single use of tokens and proofs is only tracked in the memory of this node. This is not safe in a cluster.", reason);
        return new InMemoryReplayStore();
    }

    private static ReplayStore redis(File redissonConfig, RedisStoreFactory redis) {
        try {
            ReplayStore store = redis.create(redissonConfig);
            log.info("replay protection uses Redis, configured in {}", redissonConfig);
            return store;
        } catch (IOException e) {
            // the file is there, so Redis is meant to be used: do not fall back silently to a store that does not see the other nodes
            throw new IllegalStateException("could not read " + redissonConfig, e);
        }
    }
}
