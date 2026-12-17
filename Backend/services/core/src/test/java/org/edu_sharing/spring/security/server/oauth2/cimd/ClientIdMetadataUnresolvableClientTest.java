package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The authorizations of a client that cannot be resolved any more (removed from the list, document rejected): they stay in the table, and what
 * touches them is answered as for a token that does not exist, never with a server error. The requests are those of an authenticated client
 * of the configuration: the client of the authorization itself cannot authenticate without its document.
 */
class ClientIdMetadataUnresolvableClientTest {

    private static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

    private CimdFlowFixture fixture;
    private Authentication staticClient;

    @BeforeEach
    void setUp() {
        fixture = new CimdFlowFixture();
        staticClient = fixture.principalOf(fixture.staticClient, ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    @DisplayName("F-005 AC-52 a refresh for an unresolvable client is invalid_grant")
    void aRefreshForAnUnresolvableClientIsInvalidGrant() {
        // Arrange
        fixture.authorize("code-1");
        String refreshToken = fixture.exchangeCode("code-1").getRefreshToken().getTokenValue();
        fixture.allowClient(false);

        // Act
        OAuth2AuthenticationException removed = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.tokenEndpoint.authenticate(new OAuth2RefreshTokenAuthenticationToken(refreshToken, staticClient, Set.of(), Map.of())));
        fixture.allowClient(true);
        fixture.document.set(Optional.empty());
        OAuth2AuthenticationException rejected = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.tokenEndpoint.authenticate(new OAuth2RefreshTokenAuthenticationToken(refreshToken, staticClient, Set.of(), Map.of())));
        OAuth2AuthenticationException theClientItself = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticateForRefresh(CimdFlowFixture.CLIENT_ID));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(removed));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(rejected));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(theClientItself), "listed but unresolvable, see the test below");
        assertEquals(1, fixture.authorizationCount(), "nothing was changed");
    }

    @Test
    @DisplayName("F-005 AC-52 a refresh without client authentication is invalid_grant for a listed client that cannot be resolved, invalid_client for an unlisted one")
    void aRefreshWithoutClientAuthenticationOfAListedUnresolvableClientIsInvalidGrant() {
        // Arrange
        fixture.authorize("code-1");
        fixture.exchangeCode("code-1");
        fixture.document.set(Optional.empty());

        // Act
        OAuth2AuthenticationException listed = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticateForRefresh(CimdFlowFixture.CLIENT_ID));
        OAuth2AuthenticationException unlisted = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticateForRefresh("https://unlisted.example.org/client.json"));
        OAuth2AuthenticationException staticUnknown = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticateForRefresh("no-such-static-client"));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(listed));
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(unlisted));
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(staticUnknown));
    }

    @Test
    @DisplayName("F-005 AC-53 a token exchange for an unresolvable client is invalid_grant")
    void aTokenExchangeForAnUnresolvableClientIsInvalidGrant() {
        // Arrange
        fixture.authorize("code-1");
        String accessToken = fixture.exchangeCode("code-1").getAccessToken().getTokenValue();
        OAuth2TokenExchangeAuthenticationToken request = new OAuth2TokenExchangeAuthenticationToken(ACCESS_TOKEN_TYPE, accessToken,
                ACCESS_TOKEN_TYPE, staticClient, null, null, Set.of(), Set.of(), Set.of(), Map.of());
        assertNotNull(((OAuth2AccessTokenAuthenticationToken) fixture.tokenEndpoint.authenticate(request)).getAccessToken(),
                "the exchange works while the client can be resolved");
        fixture.allowClient(false);

        // Act
        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class, () -> fixture.tokenEndpoint.authenticate(request));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(exception));
    }

    @Test
    @DisplayName("F-005 AC-54 introspection of such a token is inactive")
    void introspectionOfSuchATokenIsInactive() {
        // Arrange
        fixture.authorize("code-1");
        String accessToken = fixture.exchangeCode("code-1").getAccessToken().getTokenValue();
        OAuth2TokenIntrospectionAuthenticationProvider provider = new OAuth2TokenIntrospectionAuthenticationProvider(fixture.sources, fixture.authorizations);
        boolean activeBefore = ((OAuth2TokenIntrospectionAuthenticationToken) provider.authenticate(
                new OAuth2TokenIntrospectionAuthenticationToken(accessToken, staticClient, null, Map.of()))).getTokenClaims().isActive();
        fixture.allowClient(false);

        // Act
        OAuth2TokenIntrospectionAuthenticationToken result = (OAuth2TokenIntrospectionAuthenticationToken) provider.authenticate(
                new OAuth2TokenIntrospectionAuthenticationToken(accessToken, staticClient, null, Map.of()));

        // Assert
        assertTrue(activeBefore);
        assertFalse(result.getTokenClaims().isActive());
    }

    @Test
    @DisplayName("F-005 AC-55 revocation of such a token answers 200")
    void revocationOfSuchATokenAnswers200() {
        // Arrange
        fixture.authorize("code-1");
        String accessToken = fixture.exchangeCode("code-1").getAccessToken().getTokenValue();
        fixture.allowClient(false);
        OAuth2TokenRevocationAuthenticationProvider provider = new OAuth2TokenRevocationAuthenticationProvider(fixture.authorizations);

        // Act
        // the revocation endpoint filter answers 200 whenever the provider returns, as it does for a token it does not know (RFC 7009)
        Authentication result = assertDoesNotThrow(
                () -> provider.authenticate(new OAuth2TokenRevocationAuthenticationToken(accessToken, staticClient, "access_token")));

        // Assert
        assertNotNull(result);
        assertEquals(1, fixture.authorizationCount(), "nothing was changed");
        assertNull(fixture.authorizations.findByToken(accessToken, OAuth2TokenType.ACCESS_TOKEN), "the authorization is not found without its client");
        fixture.allowClient(true);
        assertNotNull(fixture.authorizations.findByToken(accessToken, OAuth2TokenType.ACCESS_TOKEN), "and it is still there, not revoked");
    }
}
