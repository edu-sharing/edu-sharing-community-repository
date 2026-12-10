package org.edu_sharing.spring.security.server.oauth2.delegated;

import lombok.extern.slf4j.Slf4j;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;

/**
 * A {@link ReplayStore} in the Redis the sessions of this repository are kept in. It creates its own client from the same file the session
 * manager is configured with ({@code ${catalina.base}/conf/redisson.yaml}).
 * <p>
 * Redisson is a {@code provided} dependency, its classes exist only in the Tomcat lib folder of a deployment that uses Redis. This is the only
 * class that touches them: it is instantiated by {@link ReplayStoreFactory} only if that file exists.
 * <p>
 * Fails closed: if Redis cannot be reached, nothing is marked as used for the first time.
 */
@Slf4j
public class RedisReplayStore implements ReplayStore {

    private static final String KEY_PREFIX = "edu-sharing:replay:";

    private final RedissonClient client;

    public RedisReplayStore(File redissonConfig) throws IOException {
        this(Redisson.create(Config.fromYAML(redissonConfig)));
    }

    /** For tests. */
    RedisReplayStore(RedissonClient client) {
        this.client = client;
    }

    @Override
    public boolean markUsed(String namespace, String id, Duration ttl) {
        try {
            // the id comes from a token of a caller: hash it, so that the length of the key is bounded
            String key = KEY_PREFIX + namespace + ":" + sha256(id);
            return client.getBucket(key, StringCodec.INSTANCE).setIfAbsent("1", ttl);
        } catch (RuntimeException e) {
            log.error("replay store (Redis) failed, treating the {} id as replayed: {}", namespace, e.getMessage());
            return false;
        }
    }

    @Override
    public void close() {
        try {
            client.shutdown();
        } catch (RuntimeException e) {
            log.warn("could not shut down the Redis client of the replay store: {}", e.getMessage());
        }
    }

    private static String sha256(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
