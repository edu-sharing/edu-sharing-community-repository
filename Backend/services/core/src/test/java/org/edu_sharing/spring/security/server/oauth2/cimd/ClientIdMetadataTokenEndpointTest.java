package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.edu_sharing.spring.security.server.oauth2.ResourceTokenExchangeAuthenticationProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;

import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The token endpoint for clients of client id metadata documents: the provider chain of the configuration with a real authorization service. */
class ClientIdMetadataTokenEndpointTest {

    private CimdFlowFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new CimdFlowFixture();
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    @DisplayName("F-005 AC-43 accepts a request without client authentication when the document allows none")
    void acceptsARequestWithoutClientAuthenticationWhenTheDocumentAllowsNone() {
        // Arrange
        fixture.authorize("code-ok");
        fixture.authorize("code-wrong-verifier");
        fixture.authorize("code-no-verifier");

        // Act
        OAuth2AccessTokenAuthenticationToken accepted = fixture.exchangeCode("code-ok");
        OAuth2AuthenticationException wrongVerifier = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticatePublicClient("code-wrong-verifier", "another-code-verifier-of-at-least-forty-three-characters-0123"));
        OAuth2AuthenticationException noVerifier = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticatePublicClient("code-no-verifier", null));

        // Assert
        assertNotNull(accepted.getAccessToken());
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(wrongVerifier), "PKCE is checked as for any public client");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(noVerifier));
    }

    @Test
    @DisplayName("F-005 AC-44 accepts a client assertion only for a document that allows private_key_jwt")
    void acceptsAClientAssertionOnlyForADocumentThatAllowsPrivateKeyJwt() throws Exception {
        // Arrange
        ECKey otherKey = new ECKeyGenerator(Curve.P_256).keyID("client-key").generate();
        fixture.document.set(java.util.Optional.of(fixture.document(Set.of(ClientAuthenticationMethod.PRIVATE_KEY_JWT),
                Set.of("authorization_code", "refresh_token"))));
        fixture.authorize("code-1");
        Map<String, Object> parameters = Map.of(OAuth2ParameterNames.GRANT_TYPE, AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
                OAuth2ParameterNames.CODE, "code-1", org.springframework.security.oauth2.core.endpoint.PkceParameterNames.CODE_VERIFIER, CimdFlowFixture.VERIFIER);

        // Act
        OAuth2ClientAuthenticationToken accepted = (OAuth2ClientAuthenticationToken) fixture.clientAuthentication.authenticate(
                new OAuth2ClientAuthenticationToken(CimdFlowFixture.CLIENT_ID, CimdFlowFixture.JWT_BEARER,
                        fixture.assertion(fixture.clientKey), parameters));
        OAuth2AuthenticationException wrongKey = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.clientAuthentication.authenticate(new OAuth2ClientAuthenticationToken(CimdFlowFixture.CLIENT_ID,
                        CimdFlowFixture.JWT_BEARER, fixture.assertion(otherKey), parameters)));
        OAuth2AuthenticationException withoutAuthentication = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.authenticatePublicClient("code-1", CimdFlowFixture.VERIFIER));
        fixture.document.set(java.util.Optional.of(fixture.document(Set.of(ClientAuthenticationMethod.NONE),
                Set.of("authorization_code", "refresh_token"))));
        OAuth2AuthenticationException notAllowed = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.clientAuthentication.authenticate(new OAuth2ClientAuthenticationToken(CimdFlowFixture.CLIENT_ID,
                        CimdFlowFixture.JWT_BEARER, fixture.assertion(fixture.clientKey), parameters)));

        // Assert
        assertTrue(accepted.isAuthenticated());
        assertEquals(ClientAuthenticationMethod.PRIVATE_KEY_JWT, accepted.getClientAuthenticationMethod());
        assertEquals(CimdFlowFixture.CLIENT_ID, accepted.getRegisteredClient().getClientId());
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(wrongKey));
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(withoutAuthentication));
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(notAllowed));
    }

    @Test
    @DisplayName("F-005 AC-45 never accepts a shared secret")
    void neverAcceptsASharedSecret() throws Exception {
        // Arrange
        fixture.document.set(java.util.Optional.of(fixture.document(
                Set.of(ClientAuthenticationMethod.NONE, ClientAuthenticationMethod.PRIVATE_KEY_JWT), Set.of("authorization_code"))));
        byte[] secret = "a-shared-secret-of-at-least-32-bytes!!".getBytes();
        com.nimbusds.jwt.JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(CimdFlowFixture.CLIENT_ID).subject(CimdFlowFixture.CLIENT_ID)
                .audience(CimdFlowFixture.ISSUER).jwtID("jti-hs").expirationTime(new Date(System.currentTimeMillis() + 60_000)).build();
        SignedJWT hmac = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        hmac.sign(new MACSigner(secret));

        // Act
        OAuth2AuthenticationException basic = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.clientAuthentication.authenticate(new OAuth2ClientAuthenticationToken(CimdFlowFixture.CLIENT_ID,
                        ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret", Map.of())));
        OAuth2AuthenticationException post = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.clientAuthentication.authenticate(new OAuth2ClientAuthenticationToken(CimdFlowFixture.CLIENT_ID,
                        ClientAuthenticationMethod.CLIENT_SECRET_POST, "secret", Map.of())));
        OAuth2AuthenticationException jwt = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.clientAuthentication.authenticate(new OAuth2ClientAuthenticationToken(CimdFlowFixture.CLIENT_ID,
                        CimdFlowFixture.JWT_BEARER, hmac.serialize(), Map.of())));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(basic));
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(post));
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, CimdFlowFixture.errorOf(jwt), "client_secret_jwt is a shared secret as well");
    }

    @Test
    @DisplayName("F-005 AC-46 requires resource at the token endpoint")
    void requiresResourceAtTheTokenEndpoint() {
        // Arrange
        fixture.authorize("code-without");
        fixture.authorize("code-other");
        fixture.authorize("code-first");
        String refreshToken = fixture.exchangeCode("code-first").getRefreshToken().getTokenValue();
        OAuth2ClientAuthenticationToken withoutResource = fixture.authenticatePublicClient("code-without", CimdFlowFixture.VERIFIER);
        OAuth2ClientAuthenticationToken otherResource = fixture.authenticatePublicClient("code-other", CimdFlowFixture.VERIFIER);

        // Act
        OAuth2AuthenticationException codeWithout = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.exchangeCode(withoutResource, "code-without", Map.of()));
        OAuth2AuthenticationException codeOther = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.exchangeCode(otherResource, "code-other", Map.of(ResourceBinding.PARAMETER, "https://other.example.org/mcp")));
        OAuth2AuthenticationException refreshWithout = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.refresh(fixture.authenticateForRefresh(CimdFlowFixture.CLIENT_ID), refreshToken, Map.of()));
        OAuth2AuthenticationException refreshOther = assertThrows(OAuth2AuthenticationException.class,
                () -> fixture.refresh(fixture.authenticateForRefresh(CimdFlowFixture.CLIENT_ID), refreshToken,
                        Map.of(ResourceBinding.PARAMETER, "https://other.example.org/mcp")));
        OAuth2AccessTokenAuthenticationToken refreshed = fixture.refresh(refreshToken);

        // Assert
        assertEquals(ResourceBinding.INVALID_TARGET, CimdFlowFixture.errorOf(codeWithout));
        assertEquals(ResourceBinding.INVALID_TARGET, CimdFlowFixture.errorOf(codeOther));
        assertEquals(ResourceBinding.INVALID_TARGET, CimdFlowFixture.errorOf(refreshWithout));
        assertEquals(ResourceBinding.INVALID_TARGET, CimdFlowFixture.errorOf(refreshOther));
        assertNotNull(refreshed.getAccessToken(), "with the granted resource the same refresh token still works");
    }

    @Test
    @DisplayName("F-005 AC-47 issues an access token for the granted resource only")
    void issuesAnAccessTokenForTheGrantedResourceOnly() throws Exception {
        // Arrange
        fixture.authorize("code-1");

        // Act
        OAuth2AccessTokenAuthenticationToken result = fixture.exchangeCode("code-1");
        OAuth2AccessTokenAuthenticationToken refreshed = fixture.refresh(result.getRefreshToken().getTokenValue());

        // Assert
        for (OAuth2AccessToken token : List.of(result.getAccessToken(), refreshed.getAccessToken())) {
            JWTClaimsSet claims = SignedJWT.parse(token.getTokenValue()).getJWTClaimsSet();
            assertEquals(List.of(CimdFlowFixture.RESOURCE), claims.getAudience());
            assertEquals(Set.of("mcp"), token.getScopes());
            assertEquals(CimdFlowFixture.USER, claims.getSubject());
        }
    }

    @Test
    @DisplayName("F-005 AC-49 issues a refresh token and rotates it")
    void issuesARefreshTokenAndRotatesIt() {
        // Arrange
        fixture.authorize("code-1");

        // Act
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        OAuth2RefreshToken third = fixture.refresh(second.getTokenValue()).getRefreshToken();
        // the new one works; the old ones are checked last, a rotated token that is presented revokes the authorization (F-008 AC-47)
        OAuth2RefreshToken fourth = fixture.refresh(third.getTokenValue()).getRefreshToken();
        OAuth2AuthenticationException oldOne = assertThrows(OAuth2AuthenticationException.class, () -> fixture.refresh(first.getTokenValue()));

        // Assert
        assertNotNull(first, "the code response has a refresh token");
        assertNotNull(second, "every refresh issues a new one");
        assertNotEquals(first.getTokenValue(), second.getTokenValue());
        assertNotEquals(second.getTokenValue(), third.getTokenValue());
        assertNotNull(fourth, "the new one works");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(oldOne), "the old one is invalid");
    }

    @Test
    @DisplayName("F-005 AC-50 refuses a refresh after the absolute lifetime")
    void refusesARefreshAfterTheAbsoluteLifetime() {
        // Arrange
        fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        fixture.offset.set(Duration.ofDays(29));
        OAuth2RefreshToken refreshedLate = fixture.refresh(first.getTokenValue()).getRefreshToken();
        fixture.offset.set(Duration.ofDays(31));

        // Act
        OAuth2AuthenticationException expired = assertThrows(OAuth2AuthenticationException.class, () -> fixture.refresh(refreshedLate.getTokenValue()));

        // Assert
        assertNotNull(refreshedLate, "29 days after the authorization is within the lifetime");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(expired),
                "31 days after the authorization, though the token itself is two days old: refreshing did not extend it");
    }

    @Test
    @DisplayName("F-005 AC-51 reuse of a rotated refresh token revokes the authorization and its exchanged children")
    void reuseOfARotatedRefreshTokenRevokesTheAuthorizationAndItsExchangedChildren() {
        // Arrange
        org.springframework.security.oauth2.server.authorization.OAuth2Authorization parent = fixture.authorize("code-1");
        OAuth2RefreshToken first = fixture.exchangeCode("code-1").getRefreshToken();
        OAuth2RefreshToken second = fixture.refresh(first.getTokenValue()).getRefreshToken();
        java.time.Instant now = java.time.Instant.now();
        fixture.authorizations.save(org.springframework.security.oauth2.server.authorization.OAuth2Authorization.withRegisteredClient(fixture.staticClient)
                .id("exchanged-child").principalName(CimdFlowFixture.USER).authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .attribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN, parent.getId())
                .token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "child-access", now, now.plusSeconds(300), Set.of("mcp"))).build());
        List<String> hashes = fixture.jdbc.queryForList("SELECT hash FROM oauth2_rotated_refresh_token WHERE authorization_id = ?", String.class,
                parent.getId());
        int before = fixture.authorizationCount();

        // Act
        OAuth2AuthenticationException reuse = assertThrows(OAuth2AuthenticationException.class, () -> fixture.refresh(first.getTokenValue()));
        OAuth2AuthenticationException current = assertThrows(OAuth2AuthenticationException.class, () -> fixture.refresh(second.getTokenValue()));

        // Assert
        assertEquals(List.of(sha256Hex(first.getTokenValue())), hashes, "the hash of the token rotated out is kept in the table");
        assertEquals(2, before, "the authorization and its exchanged child");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(reuse));
        assertEquals(0, fixture.authorizationCount(), "the authorization and the authorization exchanged from it are gone");
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, CimdFlowFixture.errorOf(current), "the refresh token that was current is revoked with it");
    }

    private static String sha256Hex(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
