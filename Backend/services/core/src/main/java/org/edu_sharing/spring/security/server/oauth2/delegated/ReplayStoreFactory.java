package org.edu_sharing.spring.security.server.oauth2.delegated;

import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;

/**
 * Chooses the {@link ReplayStore}: Redis when the deployment has configured it for the sessions, otherwise the memory of this JVM.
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

    /**
     * @param redissonConfig the Redisson configuration; may be null or missing, then the store is in memory
     */
    public static ReplayStore create(File redissonConfig) {
        if (redissonConfig == null || !redissonConfig.isFile()) {
            log.warn("no Redis configuration found ({}): single use of tokens and proofs is only tracked in the memory of this node. "
                    + "This is not safe in a cluster.", redissonConfig);
            return new InMemoryReplayStore();
        }
        try {
            log.info("replay protection uses Redis, configured in {}", redissonConfig);
            return new RedisReplayStore(redissonConfig);
        } catch (IOException e) {
            // the file is there, so Redis is meant to be used: do not fall back silently to a store that does not see the other nodes
            throw new IllegalStateException("could not read " + redissonConfig, e);
        }
    }
}
