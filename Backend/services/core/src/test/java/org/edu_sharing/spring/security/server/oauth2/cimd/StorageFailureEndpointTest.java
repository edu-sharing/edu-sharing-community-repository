package org.edu_sharing.spring.security.server.oauth2.cimd;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.edu_sharing.spring.security.basic.EduSharingPrincipal;
import org.edu_sharing.spring.security.server.oauth2.StorageFailureFilter;
import org.edu_sharing.spring.security.server.oauth2.StorageFailureProbe;
import org.edu_sharing.spring.security.server.oauth2.StorageFailureProbe.Answer;
import org.edu_sharing.spring.security.server.oauth2.persistence.AlfrescoOAuth2AuthorizationService;
import org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2StorageException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceAuthorizationRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceAuthorizationRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceVerificationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceVerificationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A storage failure (the tables are gone) at every endpoint of the authorization server (F-008 AC-20 to AC-24, AC-54): the real storage service
 * on the database of the flow fixture, Spring's providers of the endpoint, and the filter that translates the exception.
 */
class StorageFailureEndpointTest {

    private static final String TOKEN = "/oauth2server/token";
    private static final String DEVICE_AUTHORIZATION = "/oauth2server/device_authorization_endpoint";
    private static final String REVOKE = "/oauth2server/revoke";
    private static final String INTROSPECT = "/oauth2server/introspect";
    private static final String DEVICE_VERIFICATION = "/oauth2server/device_verification";

    private CimdFlowFixture fixture;
    private OAuth2ClientAuthenticationToken confidentialClient;

    @BeforeEach
    void setUp() {
        fixture = new CimdFlowFixture();
        confidentialClient = new OAuth2ClientAuthenticationToken(fixture.staticClient, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    /** The database is gone: every read, store and remove fails. */
    private void breakTheDatabase() {
        fixture.jdbc.execute("DROP TABLE oauth2_rotated_refresh_token");
        fixture.jdbc.execute("DROP TABLE oauth2_authorization");
    }

    private static void assertNoDetails(String body) {
        for (String detail : List.of("oauth2_authorization", "Table", "SQL", "Exception", "database", "token")) {
            assertFalse(body.contains(detail), "the body does not tell " + detail + ": " + body);
        }
    }

    private static void assertServerError(Answer answer) {
        assertEquals(500, answer.status());
        assertTrue(answer.contentType().startsWith("application/json"));
        assertEquals("{\"error\":\"server_error\"}", answer.body());
        assertEquals("no-store", answer.headers().get("Cache-Control"));
    }

    @Test
    @DisplayName("F-008 AC-20 a storage failure passes every provider as an own exception, is no authentication exception and is logged once")
    void aStorageFailurePassesEveryProviderAsAnOwnExceptionAndIsLoggedOnce() {
        // Arrange
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        breakTheDatabase();
        Logger logger = (Logger) LoggerFactory.getLogger(AlfrescoOAuth2AuthorizationService.class);
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        logger.addAppender(log);

        try {
            // Act
            RuntimeException failure = assertThrows(RuntimeException.class, () -> fixture.refresh(first.getTokenValue()));

            // Assert
            assertTrue(failure instanceof OAuth2StorageException, "no other provider swallowed it or answered instead: " + failure);
            assertFalse(failure instanceof AuthenticationException);
            List<ILoggingEvent> errors = log.list.stream().filter(event -> event.getLevel() == Level.ERROR).toList();
            assertEquals(1, errors.size(), "logged once by the logger of the storage service");
            assertNotNull(errors.get(0).getThrowableProxy(), "with its cause");
            assertFalse(errors.get(0).getFormattedMessage().contains(first.getTokenValue()), "never the token");
        } finally {
            logger.detachAppender(log);
        }
    }

    @Test
    @DisplayName("F-008 AC-21 the token endpoint answers 500 with the JSON error server_error and no token")
    void theTokenEndpointAnswers500WithTheJsonErrorServerErrorAndNoToken() {
        // Arrange
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        fixture.authorize("code-2");
        breakTheDatabase();

        // Act
        Answer refresh = StorageFailureProbe.run(TOKEN, () -> fixture.refresh(first.getTokenValue()));
        Answer code = StorageFailureProbe.run(TOKEN, () -> fixture.exchangeCode("code-2"));

        // Assert
        assertServerError(refresh);
        assertServerError(code);
    }

    private RegisteredClient deviceClient() {
        return RegisteredClient.withId("device").clientId("device").clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientSecret("{noop}secret").authorizationGrantType(AuthorizationGrantType.DEVICE_CODE).scope("mcp").build();
    }

    @Test
    @DisplayName("F-008 AC-22 the device authorization endpoint answers 500 with the JSON error server_error")
    void theDeviceAuthorizationEndpointAnswers500WithTheJsonErrorServerError() {
        // Arrange
        breakTheDatabase();
        OAuth2ClientAuthenticationToken client = new OAuth2ClientAuthenticationToken(deviceClient(), ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");
        OAuth2DeviceAuthorizationRequestAuthenticationProvider provider = new OAuth2DeviceAuthorizationRequestAuthenticationProvider(fixture.authorizations);

        // Act
        Answer answer = StorageFailureProbe.run(DEVICE_AUTHORIZATION, () -> provider.authenticate(new OAuth2DeviceAuthorizationRequestAuthenticationToken(
                client, "https://repo.example.org/edu-sharing" + DEVICE_AUTHORIZATION, Set.of("mcp"), Map.of())));

        // Assert
        assertServerError(answer);
    }

    @Test
    @DisplayName("F-008 AC-23 the revocation endpoint answers 503")
    void theRevocationEndpointAnswers503() {
        // Arrange
        breakTheDatabase();
        OAuth2TokenRevocationAuthenticationProvider provider = new OAuth2TokenRevocationAuthenticationProvider(fixture.authorizations);

        // Act
        Answer answer = StorageFailureProbe.run(REVOKE, () -> provider.authenticate(new OAuth2TokenRevocationAuthenticationToken("some-token", confidentialClient, null)));

        // Assert
        assertEquals(503, answer.status());
        assertEquals("", answer.body());
    }

    @Test
    @DisplayName("F-008 AC-54 the introspection endpoint answers 503 and never active=false")
    void theIntrospectionEndpointAnswers503AndNeverActiveFalse() {
        // Arrange
        breakTheDatabase();
        OAuth2TokenIntrospectionAuthenticationProvider provider = new OAuth2TokenIntrospectionAuthenticationProvider(fixture.sources, fixture.authorizations);

        // Act
        Answer answer = StorageFailureProbe.run(INTROSPECT, () -> provider.authenticate(
                new OAuth2TokenIntrospectionAuthenticationToken("some-token", confidentialClient, null, null)));

        // Assert
        assertEquals(503, answer.status());
        assertFalse(answer.body().contains("active"));
    }

    @Test
    @DisplayName("F-008 AC-24 the authorization endpoint answers 500 with the error page, without redirect and without code, also when the consent is stored")
    void theAuthorizationEndpointAnswers500WithTheErrorPageWithoutRedirectAndWithoutCode() {
        // Arrange
        AuthorizationEndpointHarness endpoint = new AuthorizationEndpointHarness(fixture);
        endpoint.outer = new StorageFailureFilter();
        // the consent the user gives on the consent page: the state of the request that waits for it, and the scopes granted
        Map<String, String> consent = new java.util.LinkedHashMap<>();
        consent.put("client_id", CimdFlowFixture.CLIENT_ID);
        consent.put("state", "xyz");
        consent.put("scope", "mcp");
        breakTheDatabase();

        // Act
        AuthorizationEndpointHarness.Result authorize = endpoint.get(AuthorizationEndpointHarness.validRequest());
        AuthorizationEndpointHarness.Result consented = endpoint.post(consent);

        // Assert
        for (AuthorizationEndpointHarness.Result result : List.of(authorize, consented)) {
            assertEquals(500, result.status());
            assertNull(result.redirect(), "no redirect and so no code");
            assertTrue(result.contentType().startsWith("text/html"));
            assertTrue(result.body().contains("<html"), "the error page");
            assertNoDetails(result.body());
        }
    }

    @Test
    @DisplayName("F-008 AC-25 the device verification endpoint answers 500 with the error page")
    void theDeviceVerificationEndpointAnswers500WithTheErrorPage() {
        // Arrange
        breakTheDatabase();
        OAuth2DeviceVerificationAuthenticationProvider provider = new OAuth2DeviceVerificationAuthenticationProvider(fixture.sources,
                fixture.authorizations, new InMemoryOAuth2AuthorizationConsentService());
        UsernamePasswordAuthenticationToken user = UsernamePasswordAuthenticationToken.authenticated(
                new EduSharingPrincipal(CimdFlowFixture.USER, List.of(), null, (java.io.Serializable) null), null, List.of());

        // Act
        Answer answer = StorageFailureProbe.run(DEVICE_VERIFICATION, () -> provider.authenticate(
                new OAuth2DeviceVerificationAuthenticationToken(user, "USER-CODE", Map.of())));

        // Assert
        assertEquals(500, answer.status());
        assertTrue(answer.contentType().startsWith("text/html"));
        assertTrue(answer.body().contains("<html"));
        assertFalse(answer.redirected());
        assertNoDetails(answer.body());
    }

    @Test
    @DisplayName("F-008 AC-20 an exception that is no storage failure is not answered by the filter")
    void anExceptionThatIsNoStorageFailureIsNotAnsweredByTheFilter() {
        // Arrange / Act
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> StorageFailureProbe.run(TOKEN, () -> {
            throw new IllegalStateException("another failure");
        }));

        // Assert
        assertEquals("another failure", failure.getMessage());
    }
}
