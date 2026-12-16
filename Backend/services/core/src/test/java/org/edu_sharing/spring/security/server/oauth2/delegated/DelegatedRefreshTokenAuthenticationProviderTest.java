package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.jwk.ECKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.ProviderManager;
import org.junit.jupiter.api.DisplayName;
import org.edu_sharing.spring.security.server.oauth2.TokenExchangeProviderChain;
import org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedTokenFixture.dpopParameters;
import static org.edu_sharing.spring.security.server.oauth2.delegated.LaunchTestSupport.launch;
import static org.junit.jupiter.api.Assertions.*;

class DelegatedRefreshTokenAuthenticationProviderTest {

    private DelegatedTokenFixture fixture;
    private DelegatedRefreshTokenAuthenticationProvider underTest;
    private final ECKey key = DelegatedTokenFixture.key();
    private OAuth2AccessTokenAuthenticationToken exchanged;

    @BeforeEach
    void setUp() {
        fixture = new DelegatedTokenFixture();
        underTest = fixture.refreshProvider();
        exchanged = (OAuth2AccessTokenAuthenticationToken) fixture.exchangeProvider().authenticate(fixture.exchange(launch(), dpopParameters(key)));
    }

    @AfterEach
    void tearDown() {
        DelegatedTokenFixture.close();
    }

    private OAuth2RefreshTokenAuthenticationToken refresh(String refreshToken, Map<String, Object> parameters) {
        return new OAuth2RefreshTokenAuthenticationToken(refreshToken, fixture.clientPrincipal, Set.of(), parameters);
    }

    private String refreshTokenValue() {
        return exchanged.getRefreshToken().getTokenValue();
    }

    @Test
    void refreshesWithTheSameKeyAndRotatesTheRefreshToken() throws Exception {
        // Arrange
        String old = refreshTokenValue();

        // Act
        OAuth2AccessTokenAuthenticationToken result = (OAuth2AccessTokenAuthenticationToken) underTest.authenticate(refresh(old, dpopParameters(key)));

        // Assert
        OAuth2Authorization authorization = fixture.authorizationService.findByToken(result.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        assertEquals("node-1", authorization.getAccessToken().getClaims().get("node"));
        assertEquals(List.of("read", "write"), authorization.getAccessToken().getClaims().get("actions"));
        assertEquals(key.computeThumbprint().toString(), ((Map<?, ?>) authorization.getAccessToken().getClaims().get("cnf")).get("jkt"));
        assertNotEquals(old, result.getRefreshToken().getTokenValue());
        assertNull(fixture.authorizationService.findByToken(old, OAuth2TokenType.REFRESH_TOKEN));
    }

    @Test
    void rejectsAProofOfAnotherKey() {
        // Arrange
        ECKey other = DelegatedTokenFixture.key();

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(refresh(refreshTokenValue(), dpopParameters(other))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_DPOP_PROOF, e.getError().getErrorCode());
        assertNotNull(fixture.authorizationService.findByToken(refreshTokenValue(), OAuth2TokenType.REFRESH_TOKEN));
    }

    @Test
    void rejectsARefreshWithoutAProof() {
        // Arrange
        String token = refreshTokenValue();

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class, () -> underTest.authenticate(refresh(token, Map.of())));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_DPOP_PROOF, e.getError().getErrorCode());
    }

    @Test
    void rejectsARefreshAfterEightHoursFromTheFirstIssuance() {
        // Arrange
        OAuth2Authorization stored = fixture.authorizationService.findByToken(refreshTokenValue(), OAuth2TokenType.REFRESH_TOKEN);
        long nineHoursAgo = Instant.now().minus(Duration.ofHours(9)).getEpochSecond();
        fixture.authorizationService.save(OAuth2Authorization.from(stored).attribute(DelegatedAuthorization.ATTRIBUTE_FIRST_ISSUED_AT, Long.toString(nineHoursAgo)).build());

        // Act
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(refresh(refreshTokenValue(), dpopParameters(key))));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, e.getError().getErrorCode());
        assertTrue(e.getError().getDescription().contains("maximum lifetime"));
    }

    @Test
    void theRefreshTokenNeverOutlivesTheFirstIssuancePlusEightHours() {
        // Arrange
        OAuth2Authorization stored = fixture.authorizationService.findByToken(refreshTokenValue(), OAuth2TokenType.REFRESH_TOKEN);
        long sevenHoursAgo = Instant.now().minus(Duration.ofHours(7)).getEpochSecond();
        fixture.authorizationService.save(OAuth2Authorization.from(stored).attribute(DelegatedAuthorization.ATTRIBUTE_FIRST_ISSUED_AT, Long.toString(sevenHoursAgo)).build());

        // Act
        OAuth2AccessTokenAuthenticationToken result = (OAuth2AccessTokenAuthenticationToken)
                underTest.authenticate(refresh(refreshTokenValue(), dpopParameters(key)));

        // Assert
        OAuth2RefreshToken refreshToken = result.getRefreshToken();
        assertEquals(sevenHoursAgo + Duration.ofHours(8).getSeconds(), refreshToken.getExpiresAt().getEpochSecond());
    }

    @Test
    void leavesTheRefreshOfAnyOtherAuthorizationToTheDefaultProvider() {
        // Arrange
        OAuth2Authorization plain = OAuth2Authorization.withRegisteredClient(fixture.client)
                .principalName("bob")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .attribute(Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated("bob", null, List.of()))
                .refreshToken(new OAuth2RefreshToken("plain-refresh-token", Instant.now(), Instant.now().plusSeconds(60)))
                .build();
        fixture.authorizationService.save(plain);

        // Act
        var result = underTest.authenticate(refresh("plain-refresh-token", Map.of()));
        var unknown = underTest.authenticate(refresh("unknown", Map.of()));

        // Assert
        assertNull(result);
        assertNull(unknown);
    }

    @Test
    @DisplayName("F-002 AC-26 the refresh of a delegated token is unchanged next to the resource exchange")
    void theRefreshOfADelegatedTokenIsUnchangedNextToTheResourceExchange() throws Exception {
        // Arrange
        String old = refreshTokenValue();
        ProviderManager chain = new ProviderManager(
                new TokenExchangeProviderChain(List.of(fixture.exchangeProvider(), new ResourceTokenExchangeAuthenticationProvider(
                        fixture.authorizationService, fixture.tokenGenerator, fixture.proofValidator, (user, permission) -> true,
                        () -> "https://repo.example.org/edu-sharing/rest"))),
                underTest);

        // Act
        OAuth2AccessTokenAuthenticationToken result = (OAuth2AccessTokenAuthenticationToken) chain.authenticate(refresh(old, dpopParameters(key)));

        // Assert
        assertEquals(key.computeThumbprint().toString(), ((Map<?, ?>) fixture.authorizationService
                .findByToken(result.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN).getAccessToken().getClaims().get("cnf")).get("jkt"));
        assertNotNull(result.getRefreshToken());
        assertNotEquals(old, result.getRefreshToken().getTokenValue());
        assertNull(fixture.authorizationService.findByToken(old, OAuth2TokenType.REFRESH_TOKEN));
    }
}
