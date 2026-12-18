package org.edu_sharing.spring.security.server.oauth2;

import com.nimbusds.jose.jwk.ECKey;
import org.edu_sharing.repository.server.tools.security.SigningTestVector;
import org.edu_sharing.spring.security.server.oauth2.delegated.ConnectorLaunchTokenExchangeAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.delegated.InMemoryReplayStore;
import org.edu_sharing.spring.security.server.oauth2.delegated.LaunchTokenVerifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.edu_sharing.spring.security.server.oauth2.ResourceExchangeFixture.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class ResourceTokenExchangeAuthenticationProviderTest {

    private ResourceExchangeFixture fixture;
    private ResourceTokenExchangeAuthenticationProvider underTest;
    private final ECKey key = ResourceExchangeFixture.key();

    @BeforeEach
    void setUp() {
        fixture = new ResourceExchangeFixture();
        underTest = fixture.provider();
    }

    @AfterEach
    void tearDown() {
        ResourceExchangeFixture.close();
    }

    private static String error(OAuth2AuthenticationException e) {
        return e.getError().getErrorCode();
    }

    private OAuth2AccessTokenAuthenticationToken issue(OAuth2Authorization subject, Consumer<Request> change) {
        return (OAuth2AccessTokenAuthenticationToken) underTest.authenticate(fixture.exchange(subject, change));
    }

    private Map<String, Object> claimsOf(OAuth2AccessTokenAuthenticationToken result) {
        OAuth2Authorization issued = fixture.authorizationService.findByToken(result.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        assertNotNull(issued);
        return issued.getAccessToken().getClaims();
    }

    /** The error code of a refused request; nothing is saved. */
    private String refused(OAuth2Authorization subject, Consumer<Request> change) {
        OAuth2AuthenticationException e = assertThrows(OAuth2AuthenticationException.class, () -> underTest.authenticate(fixture.exchange(subject, change)));
        verify(fixture.authorizationService, never()).save(any());
        return error(e);
    }

    @Test
    @DisplayName("F-002 AC-8 exchanges an own token of a listed resource for a bearer token")
    void exchangesAnOwnTokenOfAListedResourceForABearerToken() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        OAuth2AccessTokenAuthenticationToken result = issue(subject, request -> {
        });

        // Assert
        assertEquals(OAuth2AccessToken.TokenType.BEARER, result.getAccessToken().getTokenType());
        assertEquals(ACCESS_TOKEN_TYPE, result.getAdditionalParameters().get("issued_token_type"));
        assertNotNull(fixture.authorizationService.findByToken(result.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN));
        assertFalse(claimsOf(result).containsKey("cnf"));
    }

    @Test
    @DisplayName("F-002 AC-9 issues a token with the rest audience only")
    void issuesATokenWithTheRestAudienceOnly() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        Map<String, Object> claims = claimsOf(issue(subject, request -> {
        }));

        // Assert
        assertEquals(List.of(REST_AUDIENCE), claims.get("aud"));
    }

    @Test
    @DisplayName("F-002 AC-10 sets sub azp and act")
    void setsSubAzpAndAct() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        Map<String, Object> claims = claimsOf(issue(subject, request -> {
        }));

        // Assert
        assertEquals("alice", claims.get("sub"));
        assertEquals("exchanger", claims.get("azp"));
        assertEquals(Map.of("sub", "exchanger"), claims.get("act"));
    }

    @Test
    @DisplayName("F-002 AC-11 issues a token of 5 minutes without refresh token")
    void issuesATokenOfFiveMinutesWithoutRefreshToken() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        OAuth2AccessTokenAuthenticationToken result = issue(subject, request -> {
        });

        // Assert
        assertEquals(Duration.ofMinutes(5), Duration.between(result.getAccessToken().getIssuedAt(), result.getAccessToken().getExpiresAt()));
        assertNull(result.getRefreshToken());
        OAuth2Authorization issued = fixture.authorizationService.findByToken(result.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        assertNull(issued.getRefreshToken());
    }

    @Test
    @DisplayName("F-002 AC-12 issues the intersection of requested subject and client scopes")
    void issuesTheIntersectionOfRequestedSubjectAndClientScopes() {
        // Arrange
        // "other" is a scope of the client but not of the subject token, "extra" of neither
        OAuth2Authorization subject = fixture.subject();

        // Act
        OAuth2AccessTokenAuthenticationToken result = issue(subject, request -> request.scopes = Set.of("read", "other", "extra"));

        // Assert
        assertEquals(Set.of("read"), result.getAccessToken().getScopes());
        assertEquals(Set.of("read"), claimsOf(result).get("scope"));
    }

    @Test
    @DisplayName("F-002 AC-13 without requested scope issues the intersection of subject and client scopes")
    void withoutRequestedScopeIssuesTheIntersectionOfSubjectAndClientScopes() {
        // Arrange
        OAuth2Authorization subject = fixture.subject(spec -> spec.scopes = new LinkedHashSet<>(List.of("read", "mcp:write", "extra")));

        // Act
        OAuth2AccessTokenAuthenticationToken result = issue(subject, request -> {
        });

        // Assert
        assertEquals(Set.of("read", "mcp:write"), result.getAccessToken().getScopes());
    }

    @Test
    @DisplayName("F-002 AC-14 binds the token to the dpop key only if a proof is sent")
    void bindsTheTokenToTheDpopKeyOnlyIfAProofIsSent() throws Exception {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        OAuth2AccessTokenAuthenticationToken bound = issue(subject, request -> request.parameters = dpop(proof(key, "jti-1")));
        OAuth2AccessTokenAuthenticationToken bearer = issue(subject, request -> {
        });

        // Assert
        assertEquals(OAuth2AccessToken.TokenType.DPOP, bound.getAccessToken().getTokenType());
        assertEquals(key.computeThumbprint().toString(), ((Map<?, ?>) claimsOf(bound).get("cnf")).get("jkt"));
        assertEquals(OAuth2AccessToken.TokenType.BEARER, bearer.getAccessToken().getTokenType());
        assertFalse(claimsOf(bearer).containsKey("cnf"));
    }

    @Test
    @DisplayName("F-002 AC-15 refuses an invalid dpop proof")
    void refusesAnInvalidDpopProof() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();
        issue(subject, request -> request.parameters = dpop(proof(key, "jti-replayed")));
        verify(fixture.authorizationService).save(any());
        org.mockito.Mockito.clearInvocations(fixture.authorizationService);

        // Act
        String garbage = refused(subject, request -> request.parameters = dpop("not-a-proof"));
        String replay = refused(subject, request -> request.parameters = dpop(proof(key, "jti-replayed")));

        // Assert
        assertEquals("invalid_dpop_proof", garbage);
        assertEquals("invalid_dpop_proof", replay);
    }

    @Test
    @DisplayName("F-002 AC-16 refuses an unknown subject token with invalid_grant")
    void refusesAnUnknownSubjectTokenWithInvalidGrant() {
        // Arrange
        OAuth2Authorization own = fixture.subject();

        // Act
        String unknown = refused(null, request -> {
        });
        String jwtOfSomeoneElse = refused(own, request -> request.subjectToken = "eyJhbGciOiJub25lIn0.e30.");

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, unknown);
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, jwtOfSomeoneElse);
    }

    @Test
    @DisplayName("F-002 AC-17 refuses an expired or invalidated subject token with invalid_grant")
    void refusesAnExpiredOrInvalidatedSubjectTokenWithInvalidGrant() {
        // Arrange
        OAuth2Authorization expired = fixture.subject(spec -> {
            spec.issuedAt = java.time.Instant.now().minusSeconds(7200);
            spec.expiresAt = java.time.Instant.now().minusSeconds(3600);
        });
        OAuth2Authorization revoked = fixture.subject(spec -> spec.invalidated = true);

        // Act
        String expiredError = refused(expired, request -> {
        });
        String revokedError = refused(revoked, request -> {
        });

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, expiredError);
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, revokedError);
    }

    @Test
    @DisplayName("F-002 AC-18 refuses a subject token of a resource that is not in exchangeFrom")
    void refusesASubjectTokenOfAResourceThatIsNotInExchangeFrom() {
        // Arrange
        OAuth2Authorization otherResource = fixture.subject(spec -> spec.audience = List.of("https://other.example.org/mcp"));
        OAuth2Authorization clientId = fixture.subject(spec -> spec.audience = List.of("exchanger"));
        OAuth2Authorization several = fixture.subject(spec -> spec.audience = List.of(RESOURCE, "https://other.example.org/mcp"));
        OAuth2Authorization restAudience = fixture.subject(spec -> spec.audience = List.of(REST_AUDIENCE));
        OAuth2Authorization none = fixture.subject(spec -> spec.audience = List.of());

        // Act
        List<String> errors = new ArrayList<>();
        for (OAuth2Authorization subject : List.of(otherResource, clientId, several, restAudience, none)) {
            errors.add(refused(subject, request -> {
            }));
        }

        // Assert
        assertEquals(List.of("invalid_grant", "invalid_grant", "invalid_grant", "invalid_grant", "invalid_grant"), errors);
    }

    @Test
    @DisplayName("F-002 AC-19 refuses a client without exchangeFrom")
    void refusesAClientWithoutExchangeFrom() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();
        RegisteredClient without = ResourceExchangeFixture.exchangingClient(ClientAuthenticationMethod.CLIENT_SECRET_BASIC, List.of());

        // Act
        String error = refused(subject, request -> request.principal = fixture.principal(without, ClientAuthenticationMethod.CLIENT_SECRET_BASIC));

        // Assert
        assertEquals(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, error);
    }

    @Test
    @DisplayName("F-002 AC-20 refuses a client without the token exchange grant")
    void refusesAClientWithoutTheTokenExchangeGrant() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();
        RegisteredClient noGrant = RegisteredClient.from(fixture.exchanger).authorizationGrantTypes(grants -> {
            grants.clear();
            grants.add(AuthorizationGrantType.CLIENT_CREDENTIALS);
        }).build();

        // Act
        String error = refused(subject, request -> request.principal = fixture.principal(noGrant, ClientAuthenticationMethod.CLIENT_SECRET_BASIC));

        // Assert
        assertEquals(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, error);
    }

    @Test
    @DisplayName("F-002 AC-21 refuses a client that is not confidential")
    void refusesAClientThatIsNotConfidential() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();
        OAuth2ClientAuthenticationToken none = fixture.principal(fixture.exchanger, ClientAuthenticationMethod.NONE);
        OAuth2ClientAuthenticationToken unauthenticated = new OAuth2ClientAuthenticationToken("exchanger", ClientAuthenticationMethod.CLIENT_SECRET_BASIC,
                "secret", null);

        // Act
        String noneError = refused(subject, request -> request.principal = none);
        String unauthenticatedError = refused(subject, request -> request.principal = unauthenticated);

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, noneError);
        assertEquals(OAuth2ErrorCodes.INVALID_CLIENT, unauthenticatedError);
    }

    @Test
    @DisplayName("F-002 AC-22 refuses an actor token")
    void refusesAnActorToken() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        String error = refused(subject, request -> request.actorToken = "actor");

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, error);
    }

    @Test
    @DisplayName("F-002 AC-23 refuses another requested token type")
    void refusesAnotherRequestedTokenType() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        String error = refused(subject, request -> request.requestedTokenType = "urn:ietf:params:oauth:token-type:refresh_token");

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, error);
    }

    @Test
    @DisplayName("F-002 AC-24 accepts only the rest audience as resource or audience")
    void acceptsOnlyTheRestAudienceAsResourceOrAudience() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        String otherResource = refused(subject, request -> request.resources = Set.of("https://other.example.org/rest"));
        String otherAudience = refused(subject, request -> request.audiences = Set.of(RESOURCE));
        String several = refused(subject, request -> request.resources = Set.of(REST_AUDIENCE, "https://other.example.org/rest"));
        String resourceAndAudience = refused(subject, request -> {
            request.resources = Set.of(REST_AUDIENCE);
            request.audiences = Set.of("https://other.example.org/rest");
        });
        OAuth2AccessTokenAuthenticationToken withResource = issue(subject, request -> request.resources = Set.of(REST_AUDIENCE));
        OAuth2AccessTokenAuthenticationToken withAudience = issue(subject, request -> request.audiences = Set.of(REST_AUDIENCE));
        OAuth2AccessTokenAuthenticationToken without = issue(subject, request -> {
        });

        // Assert
        assertEquals("invalid_target", otherResource);
        assertEquals("invalid_target", otherAudience);
        assertEquals("invalid_target", several);
        assertEquals("invalid_target", resourceAndAudience);
        assertNotNull(withResource.getAccessToken());
        assertNotNull(withAudience.getAccessToken());
        assertNotNull(without.getAccessToken());
    }

    private LaunchTokenVerifier launchVerifier() {
        return new LaunchTokenVerifier(SigningTestVector.signer("SHA256withRSA"), new InMemoryReplayStore(() -> NOW * 1000), () -> NOW);
    }

    @Test
    @DisplayName("F-002 AC-25 refuses an exchange that no provider of this repository handles")
    void refusesAnExchangeThatNoProviderOfThisRepositoryHandles() {
        // Arrange
        TokenExchangeProviderChain chain = new TokenExchangeProviderChain(List.of(
                new ConnectorLaunchTokenExchangeAuthenticationProvider(fixture.authorizationService, fixture.tokenGenerator, launchVerifier(),
                        fixture.proofValidator),
                underTest));
        OAuth2Authorization subject = fixture.subject();

        // Act
        OAuth2AuthenticationException foreignJwt = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(fixture.exchange(subject, request -> {
                    request.subjectToken = "eyJhbGciOiJub25lIn0.e30.";
                    request.subjectTokenType = JWT_TYPE;
                })));
        OAuth2AuthenticationException otherType = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(fixture.exchange(subject, request -> request.subjectTokenType = "urn:ietf:params:oauth:token-type:refresh_token")));
        Authentication handled = chain.authenticate(fixture.exchange(subject));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, error(foreignJwt));
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, error(otherType));
        assertInstanceOf(OAuth2AccessTokenAuthenticationToken.class, handled);
    }

    /** The list of the token endpoint as Spring fills it, run through the configuration of this repository. */
    private ProviderManager chain() {
        List<AuthenticationProvider> providers = new ArrayList<>();
        providers.add(new OAuth2AuthorizationCodeAuthenticationProvider(fixture.authorizationService, fixture.tokenGenerator));
        providers.add(new OAuth2RefreshTokenAuthenticationProvider(fixture.authorizationService, fixture.tokenGenerator));
        providers.add(new OAuth2TokenExchangeAuthenticationProvider(fixture.authorizationService, fixture.tokenGenerator));
        OAuth2AuthorizationServerConfig.tokenEndpointProviders(providers, fixture.tokenGenerator, fixture.authorizationService, fixture.proofValidator,
                launchVerifier(), (user, permission) -> fixture.toolPermissions.getOrDefault(user, Set.of()).contains(permission), () -> REST_AUDIENCE);
        assertTrue(providers.stream().noneMatch(provider -> provider instanceof OAuth2TokenExchangeAuthenticationProvider));
        return new ProviderManager(providers);
    }

    @Test
    @DisplayName("F-008 AC-26 a token exchange whose authorization cannot be stored issues no token and is answered as a server error")
    void aTokenExchangeWhoseAuthorizationCannotBeStoredIssuesNoToken() {
        // Arrange
        ProviderManager chain = chain();
        OAuth2Authorization subject = fixture.subject();
        org.mockito.Mockito.doThrow(new org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2StorageException("cannot be stored"))
                .when(fixture.authorizationService).save(any());
        Authentication[] issued = new Authentication[1];

        // Act
        StorageFailureProbe.Answer answer = StorageFailureProbe.run("/oauth2server/token", () -> issued[0] = chain.authenticate(fixture.exchange(subject)));

        // Assert
        assertNull(issued[0], "no token was issued, no other provider answered");
        assertEquals(500, answer.status());
        assertEquals("{\"error\":\"server_error\"}", answer.body());
    }

    @Test
    @DisplayName("F-002 AC-27 the provider chain refuses and does not issue a token through another provider")
    void theProviderChainRefusesAndDoesNotIssueATokenThroughAnotherProvider() {
        // Arrange
        ProviderManager chain = chain();
        OAuth2Authorization subject = fixture.subject();
        OAuth2Authorization otherResource = fixture.subject(spec -> spec.audience = List.of("https://other.example.org/mcp"));
        fixture.grant("bob");
        OAuth2Authorization withoutPermission = fixture.subject(spec -> spec.user = "bob");
        RegisteredClient without = ResourceExchangeFixture.exchangingClient(ClientAuthenticationMethod.CLIENT_SECRET_BASIC, List.of());

        // Act
        // Spring's standard exchange would have issued a token for each of these
        OAuth2AuthenticationException otherResourceError = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(fixture.exchange(otherResource)));
        OAuth2AuthenticationException permissionError = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(fixture.exchange(withoutPermission)));
        OAuth2AuthenticationException clientError = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(fixture.exchange(subject, request -> request.principal = fixture.principal(without,
                        ClientAuthenticationMethod.CLIENT_SECRET_BASIC))));
        OAuth2AuthenticationException foreign = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(fixture.exchange(subject, request -> request.subjectTokenType = JWT_TYPE)));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, error(otherResourceError));
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, error(permissionError));
        assertEquals(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, error(clientError));
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, error(foreign));
        verify(fixture.authorizationService, never()).save(any());
    }

    @Test
    @DisplayName("F-002 AC-27 the provider chain issues the token of the exchange")
    void theProviderChainIssuesTheTokenOfTheExchange() {
        // Arrange
        ProviderManager chain = chain();
        OAuth2Authorization subject = fixture.subject();

        // Act
        Authentication result = chain.authenticate(fixture.exchange(subject));

        // Assert
        OAuth2AccessTokenAuthenticationToken token = assertInstanceOf(OAuth2AccessTokenAuthenticationToken.class, result);
        assertEquals(Set.of("read", "mcp:write"), token.getAccessToken().getScopes());
        assertEquals(List.of(REST_AUDIENCE), claimsOf(token).get("aud"));
    }

    @Test
    @DisplayName("F-002 AC-28 refuses a user without TOOLPERMISSION_MCP and checks it for the user of the subject token")
    void refusesAUserWithoutToolpermissionMcpAndChecksItForTheUserOfTheSubjectToken() {
        // Arrange
        fixture.grant("bob", "TOOLPERMISSION_MCP_WRITE");
        OAuth2Authorization bob = fixture.subject(spec -> spec.user = "bob");

        // Act
        String error = refused(bob, request -> {
        });

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, error);
        assertEquals(List.of("bob:TOOLPERMISSION_MCP"), fixture.toolPermissionChecks);
    }

    @Test
    @DisplayName("F-002 AC-28 checks the tool permission before the scope intersection, so a user without it gets invalid_grant")
    void checksTheToolPermissionBeforeTheScopeIntersection() {
        // Arrange
        OAuth2Authorization bob = fixture.subject(spec -> spec.user = "bob");

        // Act
        String error = refused(bob, request -> request.scopes = Set.of("other"));

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_GRANT, error);
        assertEquals(List.of("bob:TOOLPERMISSION_MCP"), fixture.toolPermissionChecks);
    }

    @Test
    @DisplayName("F-002 AC-29 drops mcp:write without TOOLPERMISSION_MCP_WRITE")
    void dropsMcpWriteWithoutToolpermissionMcpWrite() {
        // Arrange
        fixture.grant("bob", "TOOLPERMISSION_MCP");
        OAuth2Authorization bob = fixture.subject(spec -> spec.user = "bob");
        OAuth2Authorization alice = fixture.subject();
        OAuth2Authorization onlyWrite = fixture.subject(spec -> {
            spec.user = "bob";
            spec.scopes = new LinkedHashSet<>(List.of("mcp:write"));
        });

        // Act
        // first: refused() verifies that no authorization was saved up to now
        String nothingLeft = refused(onlyWrite, request -> {
        });
        OAuth2AccessTokenAuthenticationToken withoutWrite = issue(bob, request -> {
        });
        OAuth2AccessTokenAuthenticationToken withWrite = issue(alice, request -> {
        });

        // Assert
        assertEquals(Set.of("read"), withoutWrite.getAccessToken().getScopes());
        assertEquals(Set.of("read"), claimsOf(withoutWrite).get("scope"));
        assertEquals(Set.of("read", "mcp:write"), withWrite.getAccessToken().getScopes());
        // nothing is left once mcp:write is dropped: invalid_scope, and refused() checked that nothing was saved
        assertEquals(OAuth2ErrorCodes.INVALID_SCOPE, nothingLeft);
    }

    @Test
    @DisplayName("F-002 AC-33 stores the origin of the exchanged authorization")
    void storesTheOriginOfTheExchangedAuthorization() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();

        // Act
        OAuth2AccessTokenAuthenticationToken result = issue(subject, request -> {
        });

        // Assert
        OAuth2Authorization issued = fixture.authorizationService.findByToken(result.getAccessToken().getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
        assertEquals(subject.getId(), issued.getAttribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN));
        assertNull(subject.getAttribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_ORIGIN));
    }

    @Test
    @DisplayName("F-002 AC-37 exchanges a dpop-bound subject token without a proof of its key")
    void exchangesADpopBoundSubjectTokenWithoutAProofOfItsKey() throws Exception {
        // Arrange
        String thumbprint = key.computeThumbprint().toString();
        OAuth2Authorization subject = fixture.subject(spec -> spec.jkt = thumbprint);

        // Act
        OAuth2AccessTokenAuthenticationToken result = issue(subject, request -> {
        });

        // Assert
        assertEquals(OAuth2AccessToken.TokenType.BEARER, result.getAccessToken().getTokenType());
    }

    @Test
    @DisplayName("F-002 AC-38 refuses an empty scope intersection with invalid_scope")
    void refusesAnEmptyScopeIntersectionWithInvalidScope() {
        // Arrange
        OAuth2Authorization subject = fixture.subject();
        OAuth2Authorization noSharedScope = fixture.subject(spec -> spec.scopes = new LinkedHashSet<>(List.of("extra")));

        // Act
        String notInSubject = refused(subject, request -> request.scopes = Set.of("other"));
        String nothing = refused(noSharedScope, request -> {
        });

        // Assert
        assertEquals(OAuth2ErrorCodes.INVALID_SCOPE, notInSubject);
        assertEquals(OAuth2ErrorCodes.INVALID_SCOPE, nothing);
    }
}
