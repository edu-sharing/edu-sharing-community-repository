package org.edu_sharing.spring.security.server.oauth2.delegated;

import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.io.File;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReplayStoreTest {

    @Test
    void inMemoryStoreAcceptsAnIdOnlyTheFirstTime() {
        // Arrange
        InMemoryReplayStore underTest = new InMemoryReplayStore();

        // Act
        boolean first = underTest.markUsed("dpop", "jti-1", Duration.ofMinutes(1));
        boolean second = underTest.markUsed("dpop", "jti-1", Duration.ofMinutes(1));

        // Assert
        assertTrue(first);
        assertFalse(second);
    }

    @Test
    void inMemoryStoreSeparatesNamespaces() {
        // Arrange
        InMemoryReplayStore underTest = new InMemoryReplayStore();

        // Act
        boolean launch = underTest.markUsed("launch", "same", Duration.ofMinutes(1));
        boolean dpop = underTest.markUsed("dpop", "same", Duration.ofMinutes(1));

        // Assert
        assertTrue(launch);
        assertTrue(dpop);
    }

    @Test
    void inMemoryStoreForgetsAnIdWhenItsTimeIsOver() {
        // Arrange
        long[] now = {1_000_000};
        InMemoryReplayStore underTest = new InMemoryReplayStore(() -> now[0]);
        underTest.markUsed("dpop", "jti-1", Duration.ofSeconds(10));

        // Act
        now[0] += 9_000;
        boolean stillRemembered = underTest.markUsed("dpop", "jti-1", Duration.ofSeconds(10));
        now[0] += 2_000;
        boolean expired = underTest.markUsed("dpop", "jti-1", Duration.ofSeconds(10));

        // Assert
        assertFalse(stillRemembered);
        assertTrue(expired);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisStoreMarksWithSetIfAbsentAndTheTtl() {
        // Arrange
        RedissonClient client = mock(RedissonClient.class);
        RBucket<Object> bucket = mock(RBucket.class);
        when(client.getBucket(anyString(), eq(StringCodec.INSTANCE))).thenReturn(bucket);
        when(bucket.setIfAbsent("1", Duration.ofSeconds(90))).thenReturn(true, false);
        RedisReplayStore underTest = new RedisReplayStore(client);

        // Act
        boolean first = underTest.markUsed("dpop", "jti-1", Duration.ofSeconds(90));
        boolean second = underTest.markUsed("dpop", "jti-1", Duration.ofSeconds(90));

        // Assert
        assertTrue(first);
        assertFalse(second);
    }

    @Test
    void redisStoreFailsClosedWhenRedisFails() {
        // Arrange
        RedissonClient client = mock(RedissonClient.class);
        when(client.getBucket(anyString(), any(org.redisson.client.codec.Codec.class))).thenThrow(new IllegalStateException("redis is down"));
        RedisReplayStore underTest = new RedisReplayStore(client);

        // Act
        boolean used = underTest.markUsed("launch", "jti-1", Duration.ofSeconds(90));

        // Assert
        assertFalse(used);
    }

    @Test
    void redisStoreShutsTheClientDownOnClose() {
        // Arrange
        RedissonClient client = mock(RedissonClient.class);
        RedisReplayStore underTest = new RedisReplayStore(client);

        // Act
        underTest.close();

        // Assert
        verify(client).shutdown();
    }

    @Test
    void usesTheMemoryWhenThereIsNoRedisConfiguration() {
        // Arrange
        File missing = new File("does-not-exist/redisson.yaml");

        // Act
        ReplayStore store = ReplayStoreFactory.create(missing);
        ReplayStore withoutFile = ReplayStoreFactory.create(null);

        // Assert
        assertInstanceOf(InMemoryReplayStore.class, store);
        assertInstanceOf(InMemoryReplayStore.class, withoutFile);
    }
}
