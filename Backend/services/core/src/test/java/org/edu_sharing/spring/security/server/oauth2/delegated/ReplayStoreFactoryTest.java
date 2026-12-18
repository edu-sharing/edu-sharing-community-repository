package org.edu_sharing.spring.security.server.oauth2.delegated;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigBeanFactory;
import com.typesafe.config.ConfigFactory;
import org.edu_sharing.spring.conditions.ConditionalOnProperty;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The choice of the replay store (F-008 AC-27 to AC-32). */
class ReplayStoreFactoryTest {

    private static final ReplayStore REDIS = mock(ReplayStore.class);

    @TempDir
    Path directory;

    private File redissonConfig() throws IOException {
        Path file = directory.resolve("redisson.yaml");
        Files.writeString(file, "singleServerConfig: {}\n");
        return file.toFile();
    }

    private static ListAppender<ILoggingEvent> capture() {
        Logger logger = (Logger) LoggerFactory.getLogger(ReplayStoreFactory.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        return appender;
    }

    private static void release(ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(ReplayStoreFactory.class)).detachAppender(appender);
    }

    @Test
    @DisplayName("F-008 AC-27 the key replayStore is auto by default, only auto, redis and memory are accepted, and it is only read with the authorization server enabled")
    void theKeyIsAutoByDefaultAndOnlyReadWithTheAuthorizationServerEnabled() throws Exception {
        // Arrange
        Config reference = ConfigFactory.parseResources(ReplayStoreFactoryTest.class.getClassLoader(), "edu-sharing.reference.conf").resolve();
        File file = redissonConfig();

        // Act
        OAuth2Config defaults = ConfigBeanFactory.create(reference.getConfig(OAuth2ConfigService.CONFIG_PATH), OAuth2Config.class);
        IllegalStateException unknown = assertThrows(IllegalStateException.class, () -> ReplayStoreFactory.create(file, "everywhere", false, f -> REDIS));
        ReplayStore upperCase = ReplayStoreFactory.create(file, "MEMORY", false, f -> REDIS);
        ConditionalOnProperty condition = DelegatedAccessConfiguration.class.getAnnotation(ConditionalOnProperty.class);

        // Assert
        assertEquals("auto", defaults.getReplayStore());
        assertEquals("auto", new OAuth2Config().getReplayStore());
        assertTrue(unknown.getMessage().contains("replayStore"), unknown.getMessage());
        assertInstanceOf(InMemoryReplayStore.class, upperCase);
        assertArrayEquals(new String[]{OAuth2ConfigService.CONFIG_PATH + ".enabled"}, condition.name(), "the replay store is a bean of the enabled authorization server only");
        assertEquals("true", condition.havingValue());
    }

    @Test
    @DisplayName("F-008 AC-28 auto with conf/redisson.yaml uses Redis")
    void autoWithTheRedisConfigurationUsesRedis() throws Exception {
        // Arrange
        File file = redissonConfig();
        AtomicInteger created = new AtomicInteger();

        // Act
        ReplayStore outsideCluster = ReplayStoreFactory.create(file, "auto", false, f -> {
            created.incrementAndGet();
            assertEquals(file, f);
            return REDIS;
        });
        ReplayStore inCluster = ReplayStoreFactory.create(file, "auto", true, f -> REDIS);

        // Assert
        assertSame(REDIS, outsideCluster);
        assertSame(REDIS, inCluster);
        assertEquals(1, created.get());
    }

    @Test
    @DisplayName("F-008 AC-29 auto without conf/redisson.yaml and with a cluster cache manager does not start and names the file and the key")
    void autoWithoutRedisInAClusterDoesNotStart() {
        // Arrange
        File missing = new File("does-not-exist/conf/redisson.yaml");
        CacheManager clustered = mock(CacheManager.class);
        CacheManager local = new ConcurrentMapCacheManager();
        OAuth2ConfigService configService = mock(OAuth2ConfigService.class);
        when(configService.getDefaultConfig()).thenReturn(new OAuth2Config());

        // Act
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ReplayStoreFactory.create(missing, "auto", true, f -> REDIS));
        IllegalStateException ofTheBean = assertThrows(IllegalStateException.class,
                () -> new DelegatedAccessConfiguration().replayStore(configService, clustered));
        ReplayStore withLocalCacheManager = new DelegatedAccessConfiguration().replayStore(configService, local);

        // Assert
        assertTrue(e.getMessage().contains("redisson.yaml"), e.getMessage());
        assertTrue(e.getMessage().contains("security.authentication.oauth2.replayStore"), e.getMessage());
        assertTrue(ofTheBean.getMessage().contains("redisson.yaml"), "the primary cache manager is not the local one: " + ofTheBean.getMessage());
        assertInstanceOf(InMemoryReplayStore.class, withLocalCacheManager, "the local cache manager of the core is no cluster");
    }

    @Test
    @DisplayName("F-008 AC-30 auto without conf/redisson.yaml and with the local cache manager uses the memory of the node with a warning")
    void autoWithoutRedisOutsideAClusterUsesTheMemory() {
        // Arrange
        File missing = new File("does-not-exist/conf/redisson.yaml");
        ListAppender<ILoggingEvent> log = capture();
        try {
            // Act
            ReplayStore store = ReplayStoreFactory.create(missing, "auto", false, f -> REDIS);
            ReplayStore withoutFile = ReplayStoreFactory.create(null, null, false, f -> REDIS);

            // Assert
            assertInstanceOf(InMemoryReplayStore.class, store);
            assertInstanceOf(InMemoryReplayStore.class, withoutFile, "no choice is auto");
            assertTrue(log.list.stream().anyMatch(event -> event.getLevel() == Level.WARN
                    && event.getFormattedMessage().contains("memory of this node")));
        } finally {
            release(log);
        }
    }

    @Test
    @DisplayName("F-008 AC-31 redis without conf/redisson.yaml does not start and names the file")
    void redisWithoutTheFileDoesNotStart() {
        // Arrange
        File missing = new File("does-not-exist/conf/redisson.yaml");

        // Act
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ReplayStoreFactory.create(missing, "redis", false, f -> REDIS));
        IllegalStateException withoutTomcat = assertThrows(IllegalStateException.class, () -> ReplayStoreFactory.create(null, "redis", false, f -> REDIS));

        // Assert
        assertTrue(e.getMessage().contains("does-not-exist"), e.getMessage());
        assertTrue(e.getMessage().contains("redisson.yaml"), e.getMessage());
        assertTrue(withoutTomcat.getMessage().contains("redisson.yaml"), withoutTomcat.getMessage());
    }

    @Test
    @DisplayName("F-008 AC-32 memory uses the memory of the node with a warning, also in a cluster and with conf/redisson.yaml")
    void memoryUsesTheMemoryOfTheNodeAlways() throws Exception {
        // Arrange
        File file = redissonConfig();
        ListAppender<ILoggingEvent> log = capture();
        try {
            // Act
            ReplayStore inCluster = ReplayStoreFactory.create(file, "memory", true, f -> {
                throw new AssertionError("Redis is not asked for");
            });
            ReplayStore withoutFile = ReplayStoreFactory.create(new File("does-not-exist/conf/redisson.yaml"), "memory", true, f -> REDIS);

            // Assert
            assertInstanceOf(InMemoryReplayStore.class, inCluster);
            assertInstanceOf(InMemoryReplayStore.class, withoutFile);
            assertEquals(2, log.list.stream().filter(event -> event.getLevel() == Level.WARN).count());
        } finally {
            release(log);
        }
    }
}
