package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.jwk.ECKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.junit.jupiter.api.DisplayName;
import org.edu_sharing.spring.security.server.oauth2.TokenExchangeProviderChain;
import org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedTokenFixture.*;
import static org.edu_sharing.spring.security.server.oauth2.delegated.LaunchTestSupport.launch;
import static org.junit.jupiter.api.Assertions.*;

class ConnectorLaunchTokenExchangeAuthenticationProviderTest {

    private DelegatedTokenFixture fixture;
    private ConnectorLaunchTokenExchangeAuthenticationProvider underTest;
    private final ECKey key = DelegatedTokenFixture.key();

    @BeforeEach
    void setUp() {
        fixture = new DelegatedTokenFixture();
        underTest = fixture.exchangeProvider();
    }

    @AfterEach
    void tearDown() {
        DelegatedTokenFixture.close();
    }

    private static String oauth2Error(OAuth2AuthenticationException e) {
        return e.getError().getErrorCode();
    }

    @Test
    void exchangesAValidLaunchTokenForADelegatedAccessTokenBoundToTheKey() throws Exception {
        // Arrange
        String launchToken = launch();

        // Act
        OAuth2AccessTokenAuthenticationToken result = (OAuth2AccessTokenAuthenticationToken)
                underTest.authenticate(fixture.exchange(launchToken, dpopParameters(key)));

        // Assert
        OAuth2AccessToken accessToken = result.getAccessToken();
        assertEquals(OAuth2AccessToken.TokenType.DPOP, accessToken.getTokenType());
        OAuth2Authorization authorization = fixture.authorizationService.findByToken(accessToken.getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        Map<String, Object> claims = authorization.getAccessToken().getClaims();
        assertEquals("alice", claims.get("sub"));
        assertEquals("node-1", claims.get("node"));
        assertEquals(List.of("read", "write"), claims.get("actions"));
        assertEquals(List.of("connector-1"), claims.get("aud"));
        assertEquals(key.computeThumbprint().toString(), ((Map<?, ?>) claims.get("cnf")).get("jkt"));
        assertEquals(Duration.ofMinutes(5), Duration.between(accessToken.getIssuedAt(), accessToken.getExpiresAt()));
        assertEquals(ACCESS_TOKEN_TYPE, result.getAdditionalParameters().get("issued_token_type"));
    }

    @Test
    void issuesARefreshTokenThatEndsWithinEightHoursAndStoresTheBinding() throws Exception {
        // Arrange
        String launchToken = launch();

        // Act
        OAuth2AccessTokenAuthenticationToken result = (OAuth2AccessTokenAuthenticationToken)
                underTest.authenticate(fixture.exchange(launchToken, dpopParameters(key)));

        // Assert
        OAuth2RefreshToken refreshToken = result.getRefreshToken();
        assertNotNull(refreshToken);
        assertTrue(refreshToken.getExpiresAt().isBefore(Instant.now().plus(DelegatedAuthorization.MAX_REFRESH_LIFETIME).plusSeconds(5)));
        OAuth2Authorization authorization = fixture.authorizationService.findByToken(refreshToken.getTokenValue(), OAuth2TokenType.REFRESH_TOKEN);
        assertEquals(key.computeThumbprint().toString(), authorization.getAttribute(DelegatedAuthorization.ATTRIBUTE_JKT));
        assertEquals("node-1", authorization.getAttribute(DelegatedAuthorization.ATTRIBUTE_NODE));
        assertEquals("alice", authorization.getPrincipalName());
        assertNotNull(authorization.getAttribute(DelegatedAuthorization.ATTRIBUTE_FIRST_ISSUED_AT));
    }

    @Test
    void leavesASubjectTokenOfAnotherTypeToTheDefaultProvider() {
        // Arrange
        String otherTyp = launch(spec -> spec.typ = "JWT");

        // Act
        var wrongTyp = underTest.authenticate(fixture.exchange(otherTyp, dpopParameters(key)));
        var wrongTokenType = underTest.authenticate(fixture.exchange(fixture.clientPrincipal, launch(), ACCESS_TOKEN_TYPE, null, dpopParameters(key)));

        // Assert
        assertNull(wrongTyp);
        assertNull(wrongTokenType);
    }

    @Test
    void rejectsASignatureOfAnotherKey() {
        // Arrange
        String token = launch(spec -> {
            try {
                spec.key = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).generate().toRSAPrivateKey();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(token, dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, oauth2Error(e));
    }

    @Test
    void rejectsAWrongIssuerAWrongAudienceAndAnExpiredToken() {
        // Arrange
        String wrongIssuer = launch(spec -> spec.claims.issuer("someone-else"));
        String wrongAudience = launch(spec -> spec.claims.audience("another-connector"));
        String expired = launch(spec -> spec.claims.issueTime(new java.util.Date((NOW_SECONDS - 300) * 1000))
                .expirationTime(new java.util.Date((NOW_SECONDS - 240) * 1000)));

        // Act
        OAuth2AuthenticationException issuer = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(wrongIssuer, dpopParameters(key))));
        OAuth2AuthenticationException audience = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(wrongAudience, dpopParameters(key))));
        OAuth2AuthenticationException expiredError = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(expired, dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, oauth2Error(issuer));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, oauth2Error(audience));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, oauth2Error(expiredError));
    }

    private static final long NOW_SECONDS = DPoPTestSupport.NOW;

    @Test
    void rejectsAReplayedLaunchToken() {
        // Arrange
        String token = launch();
        underTest.authenticate(fixture.exchange(token, dpopParameters(key)));

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(token, dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, oauth2Error(e));
        assertTrue(e.getError().getDescription().contains("already used"));
    }

    @Test
    void rejectsAnActorToken() {
        // Arrange
        String token = launch();

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(fixture.clientPrincipal, token, JWT_TYPE, "some-actor-token", dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, oauth2Error(e));
    }

    @Test
    void rejectsAClientThatDidNotAuthenticateWithAPrivateKeyJwt() {
        // Arrange
        OAuth2ClientAuthenticationToken secretClient = new OAuth2ClientAuthenticationToken(fixture.client,
                ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(secretClient, launch(), JWT_TYPE, null, dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, oauth2Error(e));
    }

    @Test
    void rejectsAClientThatIsNotAllowedTheTokenExchange() {
        // Arrange
        org.springframework.security.oauth2.server.authorization.client.RegisteredClient noExchange =
                org.springframework.security.oauth2.server.authorization.client.RegisteredClient.from(fixture.client)
                        .authorizationGrantTypes(grants -> grants.remove(org.springframework.security.oauth2.core.AuthorizationGrantType.TOKEN_EXCHANGE))
                        .build();
        OAuth2ClientAuthenticationToken principal = new OAuth2ClientAuthenticationToken(noExchange, ClientAuthenticationMethod.PRIVATE_KEY_JWT, "a");

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(principal, launch(), JWT_TYPE, null, dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, oauth2Error(e));
    }

    @Test
    void requiresADPoPProofAndDoesNotUseUpTheLaunchTokenWithoutOne() {
        // Arrange
        String token = launch();

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(token, Map.of())));
        var retried = underTest.authenticate(fixture.exchange(token, dpopParameters(key)));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_DPOP_PROOF, oauth2Error(e));
        assertNotNull(retried);
    }

    @Test
    void rejectsAProofForAnotherPath() {
        // Arrange
        String proof = DPoPTestSupport.valid(key).withHtu("https://" + DPoPTestSupport.HOST + "/edu-sharing/rest/x").jws();

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(launch(), dpopParameters(proof))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_DPOP_PROOF, oauth2Error(e));
    }

    private TokenExchangeProviderChain chainWithResourceExchange() {
        return new TokenExchangeProviderChain(List.of(underTest, new ResourceTokenExchangeAuthenticationProvider(fixture.authorizationService,
                fixture.tokenGenerator, fixture.proofValidator, (user, permission) -> true, () -> "https://repo.example.org/edu-sharing/rest")));
    }

    @Test
    @DisplayName("F-002 AC-26 the launch token exchange is unchanged next to the resource exchange")
    void theLaunchTokenExchangeIsUnchangedNextToTheResourceExchange() throws Exception {
        // Arrange
        TokenExchangeProviderChain chain = chainWithResourceExchange();

        // Act
        OAuth2AccessTokenAuthenticationToken result = (OAuth2AccessTokenAuthenticationToken) chain.authenticate(fixture.exchange(launch(), dpopParameters(key)));

        // Assert
        OAuth2AccessToken accessToken = result.getAccessToken();
        assertEquals(OAuth2AccessToken.TokenType.DPOP, accessToken.getTokenType());
        OAuth2Authorization authorization = fixture.authorizationService.findByToken(accessToken.getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        Map<String, Object> claims = authorization.getAccessToken().getClaims();
        assertEquals("alice", claims.get("sub"));
        assertEquals("node-1", claims.get("node"));
        assertEquals(List.of("connector-1"), claims.get("aud"));
        assertEquals(key.computeThumbprint().toString(), ((Map<?, ?>) claims.get("cnf")).get("jkt"));
        assertEquals(Duration.ofMinutes(5), Duration.between(accessToken.getIssuedAt(), accessToken.getExpiresAt()));
        assertNotNull(result.getRefreshToken());
        assertEquals(ACCESS_TOKEN_TYPE, result.getAdditionalParameters().get("issued_token_type"));
        assertNull(authorization.getAttribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN));
    }

    @Test
    @DisplayName("F-002 AC-39 refuses a client with exchangeFrom with unauthorized_client")
    void refusesAClientWithExchangeFromWithUnauthorizedClient() {
        // Arrange
        RegisteredClient exchanging = RegisteredClient.from(fixture.client).clientSettings(
                ClientSettings.builder().jwkSetUrl("https://connector.example.org/jwks")
                        .setting(ResourceBinding.SETTING_EXCHANGE_FROM, List.of("https://mcp.example.org/mcp")).build()).build();
        OAuth2ClientAuthenticationToken principal = new OAuth2ClientAuthenticationToken(exchanging, ClientAuthenticationMethod.PRIVATE_KEY_JWT, "assertion");
        String launchToken = launch();

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(fixture.exchange(principal, launchToken, JWT_TYPE, null, dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, oauth2Error(e));
    }
}
