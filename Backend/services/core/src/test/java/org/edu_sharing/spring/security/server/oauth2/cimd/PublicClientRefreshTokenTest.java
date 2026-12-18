package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.edu_sharing.spring.security.server.oauth2.RefreshTokenGuard;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.edu_sharing.spring.security.server.oauth2.persistence.RotatedRefreshTokenReuseException;
import org.edu_sharing.spring.security.server.oauth2.persistence.AlfrescoOAuth2AuthorizationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The refresh tokens of public clients (F-008 AC-12 to AC-19, AC-47 to AC-49, AC-55) through the provider chain of the configuration with the real
 * authorization service: the clients of a client metadata document and a static client with the method none.
 */
class PublicClientRefreshTokenTest {

    private static final Map<String, Object> GRANT_REFRESH = Map.of(OAuth2ParameterNames.GRANT_TYPE, AuthorizationGrantType.REFRESH_TOKEN.getValue());

    private CimdFlowFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new CimdFlowFixture();
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    private static String sha256Hex(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> rotatedHashes() {
        return fixture.jdbc.queryForList("SELECT hash FROM oauth2_rotated_refresh_token ORDER BY hash", String.class);
    }

    private int rotatedCount() {
        return fixture.jdbc.queryForObject("SELECT COUNT(*) FROM oauth2_rotated_refresh_token", Integer.class);
    }

    private OAuth2Authorization stored(String refreshToken) {
        return fixture.authorizations.findByToken(refreshToken, OAuth2TokenType.REFRESH_TOKEN);
    }

    private static String errorOfRefused(Runnable refresh) {
        return CimdFlowFixture.errorOf(assertThrows(OAuth2AuthenticationException.class, refresh::run));
    }

    /** The code exchange of the client of the document with its key (private_key_jwt); the document has to allow the method. */
    private OAuth2RefreshToken exchangeCodeWithKey(String code) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put(OAuth2ParameterNames.GRANT_TYPE, AuthorizationGrantType.AUTHORIZATION_CODE.getValue());
        parameters.put(OAuth2ParameterNames.CODE, code);
        parameters.put(PkceParameterNames.CODE_VERIFIER, CimdFlowFixture.VERIFIER);
        parameters.put(ResourceBinding.PARAMETER, CimdFlowFixture.RESOURCE);
        return fixture.exchangeCode(fixture.authenticateWithKey(parameters), code, parameters).getRefreshToken();
    }

    private void allowNoneAndKey() {
        fixture.document.set(Optional.of(fixture.document(Set.of(ClientAuthenticationMethod.NONE, ClientAuthenticationMethod.PRIVATE_KEY_JWT),
                Set.of("authorization_code", "refresh_token"))));
    }

    @Test
    @DisplayName("F-008 AC-12 stores the hash of every rotated refresh token of a client metadata document in the table")
    void storesTheHashOfEveryRotatedRefreshTokenOfAClientMetadataDocument() {
        // Arrange
        OAuth2Authorization authorization = fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();

        // Act
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        OAuth2RefreshToken third = fixture.refresh(second.getTokenValue()).getRefreshToken();

        // Assert
        assertEquals(List.of(sha256Hex(first.getTokenValue()), sha256Hex(second.getTokenValue())).stream().sorted().toList(), rotatedHashes(),
                "the first and the second token, the hash of the parameter of the request; the current one is not there");
        assertEquals(authorization.getId(), fixture.jdbc.queryForObject("SELECT DISTINCT authorization_id FROM oauth2_rotated_refresh_token", String.class));
        assertEquals(third.getTokenValue(), stored(third.getTokenValue()).getRefreshToken().getToken().getTokenValue());
        assertNull(fixture.jdbc.queryForObject("SELECT rotated_refresh_token_hash FROM oauth2_authorization WHERE id = ?", String.class, authorization.getId()),
                "the old column is not written");
    }

    @Test
    @DisplayName("F-008 AC-12 stores the hash of every rotated refresh token of a static client with the method none as well")
    void storesTheHashOfEveryRotatedRefreshTokenOfAStaticClientWithTheMethodNone() {
        // Arrange
        fixture.authorizePublicStatic("code-1");
        OAuth2RefreshToken first = fixture.exchangePublicStaticCode("code-1").getRefreshToken();

        // Act
        OAuth2RefreshToken second = fixture.refreshPublicStatic(first.getTokenValue()).getRefreshToken();
        OAuth2RefreshToken third = fixture.refreshPublicStatic(second.getTokenValue()).getRefreshToken();
        String reuse = errorOfRefused(() -> fixture.refreshPublicStatic(first.getTokenValue()));

        // Assert
        assertNotNull(third);
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, reuse);
        assertEquals(0, fixture.authorizationCount(), "and the reuse revoked the authorization, with its hashes");
        assertEquals(0, rotatedCount());
    }

    @Test
    @DisplayName("F-008 AC-13 of two concurrent refresh requests with the same refresh token at most one gets tokens")
    void ofTwoConcurrentRefreshRequestsWithTheSameRefreshTokenAtMostOneGetsTokens() throws Exception {
        // Arrange
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 8; round++) {
                fixture.authorize("code-" + round);
                String token = fixture.exchangeCode("code-" + round).getRefreshToken().getTokenValue();
                CyclicBarrier barrier = new CyclicBarrier(2);
                Callable<String> refresh = () -> {
                    CimdFlowFixture.bindContext();
                    try {
                        barrier.await(10, TimeUnit.SECONDS);
                        fixture.refresh(token);
                        return "tokens";
                    } catch (OAuth2AuthenticationException e) {
                        return CimdFlowFixture.errorOf(e);
                    } finally {
                        org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder.resetContext();
                    }
                };

                // Act
                Future<String> a = pool.submit(refresh);
                Future<String> b = pool.submit(refresh);
                List<String> outcomes = new ArrayList<>(List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)));

                // Assert
                outcomes.sort(String::compareTo);
                assertEquals(List.of(OAuth2ErrorCodes.INVALID_GRANT, "tokens"), outcomes, "round " + round + ": one gets tokens, the other invalid_grant");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("F-008 AC-13 the concurrent request that lost counts as reuse: invalid_grant and the authorization is revoked in a new transaction")
    void theConcurrentRequestThatLostCountsAsReuse() {
        // Arrange: the request that loses has passed the check of the guard when the other one stores its hash and signals the reuse on its own save
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        String authorizationId = stored(first.getTokenValue()).getId();
        AuthenticationProvider losing = new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                fixture.jdbc.update("INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) VALUES (?, ?)",
                        sha256Hex(first.getTokenValue()), authorizationId);
                throw new RotatedRefreshTokenReuseException();
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return OAuth2RefreshTokenAuthenticationToken.class.isAssignableFrom(authentication);
            }
        };
        RefreshTokenGuard guard = new RefreshTokenGuard(fixture.authorizations, () -> Duration.ofDays(30), fixture.clock);
        OAuth2RefreshTokenAuthenticationToken request = new OAuth2RefreshTokenAuthenticationToken(first.getTokenValue(),
                fixture.authenticateForRefresh(CimdFlowFixture.CLIENT_ID), Set.of(), Map.of());

        // Act
        OAuth2AuthenticationException refused = assertThrows(OAuth2AuthenticationException.class, () -> guard.wrap(losing).authenticate(request));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(refused));
        assertEquals(0, fixture.authorizationCount(), "the authorization is revoked");
        assertEquals(0, rotatedCount());
    }

    @Test
    @DisplayName("F-008 AC-15 refuses a refresh after the maximum age of a public client, which a refresh does not extend")
    void refusesARefreshAfterTheMaximumAgeOfAPublicClient() {
        // Arrange
        fixture.authorizePublicStatic("code-1");
        OAuth2RefreshToken first = fixture.exchangePublicStaticCode("code-1").getRefreshToken();
        fixture.offset.set(Duration.ofDays(29));
        OAuth2RefreshToken late = fixture.refreshPublicStatic(first.getTokenValue()).getRefreshToken();
        fixture.offset.set(Duration.ofDays(31));

        // Act
        String expired = errorOfRefused(() -> fixture.refreshPublicStatic(late.getTokenValue()));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, expired, "31 days after the grant, though the token is two days old");
    }

    @Test
    @DisplayName("F-008 AC-15 a static client can set its own maximum age, longer or shorter than the default")
    void aStaticClientCanSetItsOwnMaximumAge() {
        // Arrange
        fixture.replacePublicStaticClient(CimdFlowFixture.publicStaticClient(Duration.ofDays(90)));
        fixture.authorizePublicStatic("code-long");
        OAuth2RefreshToken longLived = fixture.exchangePublicStaticCode("code-long").getRefreshToken();
        fixture.offset.set(Duration.ofDays(60));
        OAuth2RefreshToken within = fixture.refreshPublicStatic(longLived.getTokenValue()).getRefreshToken();
        fixture.offset.set(Duration.ofDays(91));
        String beyond = errorOfRefused(() -> fixture.refreshPublicStatic(within.getTokenValue()));
        fixture.offset.set(Duration.ZERO);
        fixture.replacePublicStaticClient(CimdFlowFixture.publicStaticClient(Duration.ofDays(2)));
        fixture.authorizePublicStatic("code-short");
        OAuth2RefreshToken shortLived = fixture.exchangePublicStaticCode("code-short").getRefreshToken();
        fixture.offset.set(Duration.ofDays(3));

        // Act
        String shortExpired = errorOfRefused(() -> fixture.refreshPublicStatic(shortLived.getTokenValue()));

        // Assert
        assertNotNull(within, "60 days are within the 90 days of the client, though beyond the default of 30");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, beyond);
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, shortExpired, "3 days are beyond the 2 days of the client, within the default");
    }

    @Test
    @DisplayName("F-008 AC-15 the maximum age of the configuration counts for the client of a document and is asked for on every refresh")
    void theMaximumAgeOfTheConfigurationCountsAndIsAskedForOnEveryRefresh() {
        // Arrange
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        fixture.offset.set(Duration.ofDays(8));
        fixture.refreshTokenMaxAge.set(Duration.ofDays(7));

        // Act
        String refused = errorOfRefused(() -> fixture.refresh(first.getTokenValue()));
        fixture.refreshTokenMaxAge.set(Duration.ofDays(30));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, refused);
    }

    @Test
    @DisplayName("F-008 AC-17 stores the authentication method and the time of the grant with the first refresh token, a refresh keeps both")
    void storesTheAuthenticationMethodAndTheTimeOfTheGrantWithTheFirstRefreshToken() {
        // Arrange
        fixture.authorize("code-1");
        fixture.offset.set(Duration.ofHours(1));
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        OAuth2Authorization afterGrant = stored(first.getTokenValue());
        fixture.offset.set(Duration.ofDays(2));

        // Act
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        OAuth2Authorization afterRefresh = stored(second.getTokenValue());

        // Assert
        String method = afterGrant.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD);
        String at = afterGrant.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT);
        assertEquals("none", method);
        assertTrue(Duration.between(Instant.now(), Instant.parse(at)).minus(Duration.ofHours(1)).abs().getSeconds() < 30, "the time of the grant by the clock");
        assertEquals(method, afterRefresh.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD));
        assertEquals(at, afterRefresh.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT), "unchanged by the refresh");
    }

    @Test
    @DisplayName("F-008 AC-18 refuses a refresh without client authentication when the authorization was made with private_key_jwt")
    void refusesARefreshWithoutClientAuthenticationWhenTheAuthorizationWasMadeWithPrivateKeyJwt() {
        // Arrange
        allowNoneAndKey();
        fixture.authorize("code-1");
        OAuth2RefreshToken first = exchangeCodeWithKey("code-1");
        OAuth2Authorization authorization = stored(first.getTokenValue());

        // Act
        String withNone = errorOfRefused(() -> fixture.refresh(first.getTokenValue()));
        OAuth2RefreshToken withKey = fixture.refresh(fixture.authenticateWithKey(GRANT_REFRESH), first.getTokenValue(),
                Map.of(ResourceBinding.PARAMETER, CimdFlowFixture.RESOURCE)).getRefreshToken();

        // Assert
        assertEquals("private_key_jwt", authorization.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, withNone);
        assertNotNull(withKey, "with private_key_jwt it is accepted as before");
    }

    @Test
    @DisplayName("F-008 AC-19 an authorization without the method is refused for none if the client also allows private_key_jwt, accepted otherwise")
    void anAuthorizationWithoutTheMethodIsRefusedForNoneIfTheClientAlsoAllowsPrivateKeyJwt() {
        // Arrange: made before the feature, so without the attributes
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        fixture.authorizations.save(OAuth2Authorization.from(stored(first.getTokenValue()))
                .attributes(attributes -> {
                    attributes.remove(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD);
                    attributes.remove(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT);
                }).build());
        OAuth2Authorization legacy = stored(first.getTokenValue());
        allowNoneAndKey();

        // Act
        String refused = errorOfRefused(() -> fixture.refresh(first.getTokenValue()));
        fixture.document.set(Optional.of(fixture.document(Set.of(ClientAuthenticationMethod.NONE), Set.of("authorization_code", "refresh_token"))));
        OAuth2RefreshToken accepted = fixture.refresh(first.getTokenValue()).getRefreshToken();

        // Assert
        assertNull(legacy.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, refused);
        assertNotNull(accepted);
    }

    @Test
    @DisplayName("F-008 AC-47 presenting any rotated refresh token revokes the authorization and the ones exchanged from it, by its own client only")
    void presentingAnyRotatedRefreshTokenRevokesTheAuthorizationByItsOwnClientOnly() {
        // Arrange
        OAuth2Authorization parent = fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        OAuth2RefreshToken third = fixture.refresh(second.getTokenValue()).getRefreshToken();
        Instant now = Instant.now();
        fixture.authorizations.save(OAuth2Authorization.withRegisteredClient(fixture.staticClient).id("exchanged-child")
                .principalName(CimdFlowFixture.USER).authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .attribute(org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN, parent.getId())
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "child-access", now, now.plusSeconds(300), Set.of("mcp"))).build());

        // Act
        String byOtherClient = errorOfRefused(() -> fixture.refreshPublicStatic(first.getTokenValue()));
        int afterOtherClient = fixture.authorizationCount();
        // the first token is not the one rotated last: before F-008 it was refused without revoking
        String byOwnClient = errorOfRefused(() -> fixture.refresh(first.getTokenValue()));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, byOtherClient);
        assertEquals(2, afterOtherClient, "a client that was not issued the token revokes nothing");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, byOwnClient);
        assertEquals(0, fixture.authorizationCount(), "the authorization and the one exchanged from it are gone");
        assertNull(stored(third.getTokenValue()), "the current token is revoked with it");
    }

    @Test
    @DisplayName("F-008 AC-48 a refresh refused because of the maximum age removes the authorization together with its rotated hashes")
    void aRefreshRefusedBecauseOfTheMaximumAgeRemovesTheAuthorizationTogetherWithItsRotatedHashes() {
        // Arrange
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        int hashesBefore = rotatedCount();
        fixture.offset.set(Duration.ofDays(31));

        // Act
        String refused = errorOfRefused(() -> fixture.refresh(second.getTokenValue()));

        // Assert
        assertEquals(1, hashesBefore);
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, refused);
        assertEquals(0, fixture.authorizationCount());
        assertEquals(0, rotatedCount());
    }

    @Test
    @DisplayName("F-008 AC-49 the refresh token expiry of a static client still applies next to the maximum age, whichever ends first")
    void theRefreshTokenExpiryOfAStaticClientStillAppliesNextToTheMaximumAge() throws Exception {
        // Arrange: the token itself lives one second, the maximum age is the default 30 days
        fixture.replacePublicStaticClient(withRefreshTokenTimeToLive(Duration.ofSeconds(1)));
        fixture.authorizePublicStatic("code-1");
        OAuth2RefreshToken first = fixture.exchangePublicStaticCode("code-1").getRefreshToken();
        Thread.sleep(1500);

        // Act
        String expired = errorOfRefused(() -> fixture.refreshPublicStatic(first.getTokenValue()));
        // and the maximum age ends first when it is the shorter one
        fixture.replacePublicStaticClient(CimdFlowFixture.publicStaticClient(Duration.ofDays(1)));
        fixture.authorizePublicStatic("code-2");
        OAuth2RefreshToken second = fixture.exchangePublicStaticCode("code-2").getRefreshToken();
        fixture.offset.set(Duration.ofDays(2));
        String tooOld = errorOfRefused(() -> fixture.refreshPublicStatic(second.getTokenValue()));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, expired);
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, tooOld);
    }

    private static org.springframework.security.oauth2.server.authorization.client.RegisteredClient withRefreshTokenTimeToLive(Duration timeToLive) {
        return org.springframework.security.oauth2.server.authorization.client.RegisteredClient.from(CimdFlowFixture.publicStaticClient(null))
                .tokenSettings(TokenSettings.builder().reuseRefreshTokens(false).refreshTokenTimeToLive(timeToLive).build()).build();
    }

    /** The authorization as a grant without an authorization code leaves it (the device code grant): the same, without the code. */
    private OAuth2Authorization withoutAuthorizationCode(OAuth2Authorization authorization) {
        return OAuth2Authorization.withRegisteredClient(fixture.client()).id(authorization.getId()).principalName(authorization.getPrincipalName())
                .authorizationGrantType(authorization.getAuthorizationGrantType()).authorizedScopes(authorization.getAuthorizedScopes())
                .attributes(attributes -> attributes.putAll(authorization.getAttributes()))
                .token(authorization.getAccessToken().getToken(), metadata -> metadata.putAll(authorization.getAccessToken().getMetadata()))
                .refreshToken(authorization.getRefreshToken().getToken()).build();
    }

    @Test
    @DisplayName("F-008 AC-55 an authorization without the time of the grant counts its age from its authorization code, and is refused without a code")
    void anAuthorizationWithoutTheTimeOfTheGrantCountsItsAgeFromItsAuthorizationCode() {
        // Arrange
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        OAuth2Authorization withCode = OAuth2Authorization.from(stored(first.getTokenValue()))
                .attributes(attributes -> attributes.remove(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT)).build();
        fixture.authorizations.save(withCode);
        fixture.offset.set(Duration.ofDays(29));
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        // a refresh keeps what the stored authorization has, so it is still without the time of the grant
        fixture.authorizations.save(withoutAuthorizationCode(stored(second.getTokenValue())));

        // Act
        String refusedWithoutCode = errorOfRefused(() -> fixture.refresh(second.getTokenValue()));
        fixture.authorize("code-2");
        OAuth2RefreshToken old = fixture.exchangeCode("code-2").getRefreshToken();
        fixture.authorizations.save(OAuth2Authorization.from(stored(old.getTokenValue()))
                .attributes(attributes -> attributes.remove(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT)).build());
        fixture.offset.set(Duration.ofDays(60));
        String refusedByCode = errorOfRefused(() -> fixture.refresh(old.getTokenValue()));

        // Assert
        assertNotNull(second, "29 days after the code are within the maximum age");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, refusedWithoutCode, "no authorization code, no attribute: refused");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, refusedByCode, "counted from the code");
    }

    @Test
    @DisplayName("F-008 AC-17 the device code grant gets the authentication method and the time as well")
    void theDeviceCodeGrantGetsTheAuthenticationMethodAndTheTimeAsWell() {
        // Arrange: the provider of the device code grant stores the authorization with its first refresh token
        OAuth2Authorization pending = fixture.authorizePublicStatic("device-authorization");
        Instant now = Instant.now();
        AuthenticationProvider deviceCode = new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                fixture.authorizations.save(OAuth2Authorization.from(pending).refreshToken(new OAuth2RefreshToken("device-refresh", now, now.plusSeconds(600))).build());
                return authentication;
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return OAuth2DeviceCodeAuthenticationToken.class.isAssignableFrom(authentication);
            }
        };
        RefreshTokenGuard guard = new RefreshTokenGuard(fixture.authorizations, () -> Duration.ofDays(30), fixture.clock);
        OAuth2ClientAuthenticationToken client = new OAuth2ClientAuthenticationToken(fixture.publicStaticClient, ClientAuthenticationMethod.NONE, null);

        // Act
        guard.wrap(deviceCode).authenticate(new OAuth2DeviceCodeAuthenticationToken("device-code", client, Map.of()));
        OAuth2Authorization stored = stored("device-refresh");

        // Assert
        assertEquals("none", stored.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD));
        assertNotNull(Instant.parse(stored.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT)));
    }
}
