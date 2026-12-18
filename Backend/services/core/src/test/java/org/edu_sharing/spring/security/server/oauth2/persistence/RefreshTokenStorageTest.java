package org.edu_sharing.spring.security.server.oauth2.persistence;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.repo.transaction.RetryingTransactionHelper.RetryingTransactionCallback;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The storage service on an in-memory database: the rotated refresh tokens of public clients (F-008 AC-12, AC-13, AC-17, AC-56) and the storage
 * failures (F-008 AC-20).
 */
class RefreshTokenStorageTest {

    private static final String PUBLIC = "public-client";
    private static final String CONFIDENTIAL = "confidential-client";

    private JdbcTemplate jdbc;
    private RegisteredClient publicClient;
    private RegisteredClient confidentialClient;
    private RetryingTransactionHelper passThrough;
    private AlfrescoOAuth2AuthorizationService underTest;

    /** A transaction helper that runs the callback in a real database transaction, so that a rollback is visible. */
    private static final class TransactionalHelper extends RetryingTransactionHelper {
        private final TransactionTemplate template;

        TransactionalHelper(JdbcTemplate jdbc) {
            this.template = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        }

        @Override
        public <R> R doInTransaction(RetryingTransactionCallback<R> cb) {
            return template.execute(status -> {
                try {
                    return cb.execute();
                } catch (RuntimeException e) {
                    throw e;
                } catch (Throwable e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    /** An attribute that cannot be stored: it fails when the authorization is written, after the hash was inserted. */
    public static final class Unstorable {
        public String getValue() {
            throw new IllegalStateException("cannot be written");
        }
    }

    @BeforeEach
    void setUp() {
        OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
        database.initializeSchema();
        jdbc = database.jdbcTemplate();
        publicClient = RegisteredClient.withId(PUBLIC).clientId(PUBLIC).clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://public.example.org/callback").build();
        confidentialClient = RegisteredClient.withId(CONFIDENTIAL).clientId(CONFIDENTIAL)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC).clientSecret("{noop}secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://confidential.example.org/callback").build();
        passThrough = passThroughHelper();
        underTest = new AlfrescoOAuth2AuthorizationService(jdbc, new InMemoryRegisteredClientRepository(publicClient, confidentialClient), passThrough,
                Clock.fixed(Instant.parse("2030-01-02T03:04:05Z"), ZoneOffset.UTC));
    }

    private static RetryingTransactionHelper passThroughHelper() {
        RetryingTransactionHelper helper = Mockito.mock(RetryingTransactionHelper.class);
        Mockito.when(helper.doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any()))
                .thenAnswer(invocation -> invocation.<RetryingTransactionCallback<Object>>getArgument(0).execute());
        Mockito.when(helper.doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any(), Mockito.anyBoolean(), Mockito.anyBoolean()))
                .thenAnswer(invocation -> invocation.<RetryingTransactionCallback<Object>>getArgument(0).execute());
        return helper;
    }

    private static OAuth2Authorization authorization(RegisteredClient client, String id, String refreshToken) {
        Instant now = Instant.now();
        return OAuth2Authorization.withRegisteredClient(client).id(id).principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-" + refreshToken, now, now.plusSeconds(300), Set.of("read")))
                .refreshToken(new OAuth2RefreshToken(refreshToken, now, now.plusSeconds(3000))).build();
    }

    private static OAuth2Authorization rotated(OAuth2Authorization stored, String newRefreshToken) {
        Instant now = Instant.now();
        return OAuth2Authorization.from(stored).refreshToken(new OAuth2RefreshToken(newRefreshToken, now, now.plusSeconds(3000))).build();
    }

    private static void asRefresh(String presentedToken, Runnable save) {
        RefreshHandover.around(RefreshHandover.hash(presentedToken), "none", () -> {
            save.run();
            return null;
        });
    }

    private List<String> rotatedHashes() {
        return jdbc.queryForList("SELECT hash FROM oauth2_rotated_refresh_token ORDER BY hash", String.class);
    }

    private String storedRefreshToken(String id) {
        return underTest.findById(id).getRefreshToken().getToken().getTokenValue();
    }

    @Test
    @DisplayName("F-008 AC-12 stores the hash of the presented refresh token of a public client, in the table and not in the old column")
    void storesTheHashOfThePresentedRefreshTokenOfAPublicClient() {
        // Arrange
        OAuth2Authorization first = authorization(publicClient, "auth-1", "token-0");
        underTest.save(first);
        OAuth2Authorization second = rotated(first, "token-1");
        // the hash is the one of the parameter of the request, which here is not the token stored (a token the client was given earlier)
        String presented = "token-0";

        // Act
        asRefresh(presented, () -> underTest.save(second));
        asRefresh("token-1", () -> underTest.save(rotated(second, "token-2")));

        // Assert
        assertEquals(List.of(RefreshHandover.hash("token-0"), RefreshHandover.hash("token-1")).stream().sorted().toList(), rotatedHashes(),
                "every rotated token, not only the last");
        assertEquals("token-2", storedRefreshToken("auth-1"));
        assertNull(jdbc.queryForObject("SELECT rotated_refresh_token_hash FROM oauth2_authorization WHERE id = 'auth-1'", String.class),
                "the old column is no longer written");
        assertEquals(64, rotatedHashes().get(0).length(), "the lower case hex of a SHA-256");
    }

    @Test
    @DisplayName("F-008 AC-12 stores the hash that the refresh guard handed over, never one derived from the stored authorization")
    void storesTheHashThatWasHandedOverAndNoneDerivedFromTheStoredAuthorization() {
        // Arrange
        OAuth2Authorization first = authorization(publicClient, "auth-1", "stored-token");
        underTest.save(first);

        // Act
        asRefresh("presented-token", () -> underTest.save(rotated(first, "new-token")));

        // Assert
        assertEquals(List.of(RefreshHandover.hash("presented-token")), rotatedHashes());
        assertFalse(rotatedHashes().contains(RefreshHandover.hash("stored-token")));
    }

    @Test
    @DisplayName("F-008 AC-12 remembers nothing of a client that keeps a secret")
    void remembersNothingOfAClientThatKeepsASecret() {
        // Arrange
        OAuth2Authorization first = authorization(confidentialClient, "auth-1", "token-0");
        underTest.save(first);

        // Act
        underTest.save(rotated(first, "token-1"));

        // Assert
        assertEquals(List.of(), rotatedHashes(), "no hand-over is needed and none is stored");
        assertEquals("token-1", storedRefreshToken("auth-1"));
    }

    @Test
    @DisplayName("F-008 AC-12 stores no hash when the new tokens cannot be stored, one transaction")
    void storesNoHashWhenTheNewTokensCannotBeStored() {
        // Arrange
        underTest = new AlfrescoOAuth2AuthorizationService(jdbc, new InMemoryRegisteredClientRepository(publicClient), new TransactionalHelper(jdbc));
        OAuth2Authorization first = authorization(publicClient, "auth-1", "token-0");
        underTest.save(first);
        OAuth2Authorization unstorable = OAuth2Authorization.from(rotated(first, "token-1")).attribute("edu_sharing.test", new Unstorable()).build();

        // Act
        OAuth2StorageException failure = assertThrows(OAuth2StorageException.class, () -> asRefresh("token-0", () -> underTest.save(unstorable)));

        // Assert
        assertNotNull(failure);
        assertEquals(List.of(), rotatedHashes(), "the hash went with the rollback");
        assertEquals("token-0", storedRefreshToken("auth-1"), "nothing of the new tokens is stored");
    }

    @Test
    @DisplayName("F-008 AC-13 a primary key conflict on the hash is a reuse signal without a database exception as cause")
    void aPrimaryKeyConflictOnTheHashIsAReuseSignalWithoutADatabaseExceptionAsCause() {
        // Arrange: two refresh requests with the same token both loaded the authorization before either of them saved
        OAuth2Authorization first = authorization(publicClient, "auth-1", "token-0");
        underTest.save(first);
        OAuth2Authorization winner = rotated(first, "token-winner");
        OAuth2Authorization loser = rotated(first, "token-loser");

        // Act
        asRefresh("token-0", () -> underTest.save(winner));
        RotatedRefreshTokenReuseException reuse = assertThrows(RotatedRefreshTokenReuseException.class,
                () -> asRefresh("token-0", () -> underTest.save(loser)));

        // Assert
        assertNull(reuse.getCause(), "no database exception as cause, so that the transaction helper does not retry it");
        assertEquals("token-winner", storedRefreshToken("auth-1"), "the second save stored nothing");
        assertEquals(List.of(RefreshHandover.hash("token-0")), rotatedHashes());
        assertTrue(underTest.revokeIfRotated("token-0", PUBLIC), "the revocation runs afterwards and removes the authorization");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM oauth2_authorization", Integer.class));
        assertEquals(List.of(), rotatedHashes(), "the hashes go with the authorization");
    }

    @Test
    @DisplayName("F-008 AC-13 the revocation of a reuse runs in a new transaction")
    void theRevocationOfAReuseRunsInANewTransaction() {
        // Arrange
        underTest.save(authorization(publicClient, "auth-1", "token-0"));

        // Act
        underTest.revokeIfRotated("token-0", PUBLIC);

        // Assert
        Mockito.verify(passThrough).doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any(), Mockito.eq(false), Mockito.eq(true));
    }

    @Test
    @DisplayName("F-008 AC-17 gives the authorization the method and the time when it gets its first refresh token, a refresh keeps both")
    void givesTheAuthorizationTheMethodAndTheTimeWhenItGetsItsFirstRefreshToken() {
        // Arrange
        Instant now = Instant.now();
        OAuth2Authorization withoutRefresh = OAuth2Authorization.withRegisteredClient(publicClient).id("auth-1").principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).build();
        underTest.save(withoutRefresh);
        OAuth2Authorization withRefresh = OAuth2Authorization.from(withoutRefresh).refreshToken(new OAuth2RefreshToken("token-0", now, now.plusSeconds(60))).build();

        // Act
        RefreshHandover.around(null, "private_key_jwt", () -> {
            underTest.save(withRefresh);
            return null;
        });
        OAuth2Authorization afterGrant = underTest.findById("auth-1");
        // the refresh is made by another method; it is not the grant, so the attributes stay
        RefreshHandover.around(RefreshHandover.hash("token-0"), "none", () -> {
            underTest.save(rotated(afterGrant, "token-1"));
            return null;
        });
        OAuth2Authorization afterRefresh = underTest.findById("auth-1");

        // Assert
        assertEquals("private_key_jwt", afterGrant.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD));
        assertEquals("2030-01-02T03:04:05Z", afterGrant.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT));
        assertEquals("private_key_jwt", afterRefresh.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD));
        assertEquals("2030-01-02T03:04:05Z", afterRefresh.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT));
        assertEquals("token-1", afterRefresh.getRefreshToken().getToken().getTokenValue());
    }

    @Test
    @DisplayName("F-008 AC-56 a save that replaces the refresh token without a handed over hash fails and stores nothing")
    void aSaveThatReplacesTheRefreshTokenWithoutAHandedOverHashFailsAndStoresNothing() {
        // Arrange
        OAuth2Authorization first = authorization(publicClient, "auth-1", "token-0");
        underTest.save(first);

        // Act
        OAuth2StorageException withoutHandover = assertThrows(OAuth2StorageException.class, () -> underTest.save(rotated(first, "token-1")));
        OAuth2StorageException withoutHash = assertThrows(OAuth2StorageException.class,
                () -> RefreshHandover.around(null, "none", () -> {
                    underTest.save(rotated(first, "token-2"));
                    return null;
                }));

        // Assert
        assertNotNull(withoutHandover);
        assertNotNull(withoutHash);
        assertEquals("token-0", storedRefreshToken("auth-1"), "nothing was stored");
        assertEquals(List.of(), rotatedHashes());
    }

    // ----- F-008 AC-20: storage failures -----

    /** The service on the database, which is gone when it is asked (Spring's service reads the metadata of the table when it is created). */
    private AlfrescoOAuth2AuthorizationService serviceOnABrokenDatabase() {
        AlfrescoOAuth2AuthorizationService service = new AlfrescoOAuth2AuthorizationService(jdbc,
                new InMemoryRegisteredClientRepository(publicClient), passThrough);
        jdbc.execute("DROP TABLE oauth2_rotated_refresh_token");
        jdbc.execute("DROP TABLE oauth2_authorization");
        return service;
    }

    /** Collects what the storage service logs. */
    private static final class ServiceLog implements AutoCloseable {
        private final Logger logger = (Logger) LoggerFactory.getLogger(AlfrescoOAuth2AuthorizationService.class);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

        ServiceLog() {
            appender.start();
            logger.addAppender(appender);
        }

        List<ILoggingEvent> errors() {
            return appender.list.stream().filter(event -> event.getLevel() == Level.ERROR).toList();
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
        }
    }

    @Test
    @DisplayName("F-008 AC-20 a failure to read, store or remove an authorization is an own exception, logged once with its cause")
    void aFailureToReadStoreOrRemoveAnAuthorizationIsAnOwnExceptionLoggedOnceWithItsCause() {
        // Arrange
        AlfrescoOAuth2AuthorizationService failing = serviceOnABrokenDatabase();
        OAuth2Authorization authorization = authorization(publicClient, "auth-1", "token-0");

        try (ServiceLog log = new ServiceLog()) {
            // Act
            OAuth2StorageException read = assertThrows(OAuth2StorageException.class, () -> failing.findById("auth-1"));
            int afterRead = log.errors().size();
            OAuth2StorageException readByToken = assertThrows(OAuth2StorageException.class, () -> failing.findByToken("token", OAuth2TokenType.REFRESH_TOKEN));
            OAuth2StorageException store = assertThrows(OAuth2StorageException.class, () -> failing.save(authorization));
            OAuth2StorageException remove = assertThrows(OAuth2StorageException.class, () -> failing.remove(authorization));
            OAuth2StorageException revoke = assertThrows(OAuth2StorageException.class, () -> failing.revokeIfRotated("token", PUBLIC));

            // Assert
            assertFalse(org.springframework.security.core.AuthenticationException.class.isInstance(read));
            assertEquals(1, afterRead, "logged once");
            assertEquals(5, log.errors().size(), "once per failure");
            for (OAuth2StorageException exception : List.of(read, readByToken, store, remove, revoke)) {
                assertTrue(exception.getCause() instanceof org.springframework.dao.DataAccessException, "with its cause");
            }
            assertTrue(log.errors().stream().allMatch(event -> event.getThrowableProxy() != null), "the log entry carries the cause");
        }
    }

    @Test
    @DisplayName("F-008 AC-20 reading is not retried, storing and removing run in the helper of the storage service")
    void readingIsNotRetriedStoringAndRemovingRunInTheHelperOfTheStorageService() {
        // Arrange
        OAuth2Authorization authorization = authorization(publicClient, "auth-1", "token-0");
        Mockito.clearInvocations(passThrough);

        // Act
        underTest.findById("auth-1");
        underTest.findByToken("token-0", OAuth2TokenType.REFRESH_TOKEN);
        Mockito.verifyNoInteractions(passThrough);
        underTest.save(authorization);
        underTest.remove(authorization);

        // Assert
        Mockito.verify(passThrough, Mockito.times(2)).doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any());
    }

    @Test
    @DisplayName("F-008 AC-20 the helper of the storage service retries once without waiting and leaves the shared helper alone")
    void theHelperOfTheStorageServiceRetriesOnceWithoutWaiting() {
        // Arrange
        RetryingTransactionHelper shared = new RetryingTransactionHelper();

        // Act
        RetryingTransactionHelper own = AlfrescoOAuth2AuthorizationService.storageTransactionHelper(null);

        // Assert
        assertEquals(2, field(own, "maxRetries"), "one try and one retry");
        assertEquals(0, field(own, "minRetryWaitMs"));
        assertEquals(0, field(own, "maxRetryWaitMs"));
        assertEquals(20, field(shared, "maxRetries"), "the helper of Alfresco is not changed");
        assertEquals(100, field(shared, "minRetryWaitMs"));
    }

    private static Object field(RetryingTransactionHelper helper, String name) {
        try {
            java.lang.reflect.Field field = RetryingTransactionHelper.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(helper);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("F-008 AC-20 an authorization whose client cannot be resolved stays not found and is no storage failure")
    void anAuthorizationWhoseClientCannotBeResolvedStaysNotFound() {
        // Arrange
        underTest.save(authorization(publicClient, "auth-1", "token-0"));
        AlfrescoOAuth2AuthorizationService withoutTheClient = new AlfrescoOAuth2AuthorizationService(jdbc,
                new InMemoryRegisteredClientRepository(confidentialClient), passThrough);

        try (ServiceLog log = new ServiceLog()) {
            // Act
            OAuth2Authorization byId = withoutTheClient.findById("auth-1");
            OAuth2Authorization byToken = withoutTheClient.findByToken("token-0", OAuth2TokenType.REFRESH_TOKEN);

            // Assert
            assertNull(byId);
            assertNull(byToken);
            assertEquals(List.of(), log.errors());
        }
    }
}
