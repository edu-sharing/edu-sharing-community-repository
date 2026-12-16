package org.edu_sharing.spring.security.server.oauth2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The resource parameter of the token endpoint, with an authorization as the authorization endpoint stores it (the resource is in the additional
 * parameters of the authorization request).
 */
class ResourceTokenRequestValidatorTest {

    private static final String RESOURCE = "https://mcp.example.org/mcp";
    private static final String CALLBACK = "https://client.example.org/callback";

    private InMemoryOAuth2AuthorizationService authorizations;
    private RegisteredClient client;
    private OAuth2ClientAuthenticationToken clientPrincipal;
    private ResourceTokenRequestValidator underTest;

    @BeforeEach
    void setUp() {
        client = RegisteredClient.withId("mcp-client")
                .clientId("mcp-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri(CALLBACK)
                .clientSettings(ClientSettings.builder().setting(ResourceBinding.SETTING_RESOURCES, List.of(RESOURCE)).build())
                .build();
        clientPrincipal = new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null);
        authorizations = new InMemoryOAuth2AuthorizationService();
        underTest = new ResourceTokenRequestValidator(authorizations);
    }

    /** The authorization of a code and a refresh token, with the resource of its authorization request if given. */
    private OAuth2Authorization authorization(String code, String refresh, String grantedResource) {
        OAuth2AuthorizationRequest.Builder request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://repo.example.org/edu-sharing/oauth2server/authorize")
                .clientId("mcp-client")
                .redirectUri(CALLBACK);
        if (grantedResource != null) {
            request.additionalParameters(Map.of(ResourceBinding.PARAMETER, grantedResource));
        }
        Instant now = Instant.now();
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
                .principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .attribute(OAuth2AuthorizationRequest.class.getName(), request.build())
                .token(new OAuth2AuthorizationCode(code, now, now.plusSeconds(300)))
                .refreshToken(new OAuth2RefreshToken(refresh, now, now.plusSeconds(3600)))
                .build();
        authorizations.save(authorization);
        return authorization;
    }

    private Authentication codeRequest(String code, Object resource) {
        Map<String, Object> parameters = new HashMap<>();
        if (resource != null) {
            parameters.put(ResourceBinding.PARAMETER, resource);
        }
        return new OAuth2AuthorizationCodeAuthenticationToken(code, clientPrincipal, CALLBACK, parameters);
    }

    private Authentication refreshRequest(String refresh, Object resource) {
        Map<String, Object> parameters = new HashMap<>();
        if (resource != null) {
            parameters.put(ResourceBinding.PARAMETER, resource);
        }
        return new OAuth2RefreshTokenAuthenticationToken(refresh, clientPrincipal, Set.of(), parameters);
    }

    private static void assertInvalidTarget(OAuth2AuthenticationException e) {
        assertEquals("invalid_target", e.getError().getErrorCode());
    }

    @Test
    @DisplayName("F-001 AC-9 code exchange without resource keeps the granted resource")
    void codeExchangeWithoutResourceKeepsTheGrantedResource() {
        // Arrange
        OAuth2Authorization authorization = authorization("code-1", "refresh-1", RESOURCE);

        // Act
        Authentication result = assertDoesNotThrow(() -> underTest.authenticate(codeRequest("code-1", null)));

        // Assert
        // nothing is changed and the request goes on to the provider that issues the token, which takes the resource from the authorization
        assertNull(result);
        assertEquals(RESOURCE, ResourceBinding.grantedResource(authorization));
        assertEquals(RESOURCE, ResourceBinding.grantedResource(authorizations.findByToken("code-1", new org.springframework.security.oauth2.server.authorization.OAuth2TokenType("code"))));
    }

    @Test
    @DisplayName("F-001 AC-10 code exchange with the granted resource is accepted")
    void codeExchangeWithTheGrantedResourceIsAccepted() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        Authentication issued = new TestingAuthenticationToken("issued", null);
        AuthenticationProvider issuer = new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                return issued;
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return OAuth2AuthorizationCodeAuthenticationToken.class.isAssignableFrom(authentication);
            }
        };
        ProviderManager chain = new ProviderManager(underTest.wrap(issuer));

        // Act
        Authentication result = chain.authenticate(codeRequest("code-1", RESOURCE));

        // Assert
        // the validator hands the request on, the next provider issues the token
        assertSame(issued, result);
    }

    @Test
    @DisplayName("F-001 AC-11 code exchange with another resource is invalid_target")
    void codeExchangeWithAnotherResourceIsInvalidTarget() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        authorization("code-2", "refresh-2", null);

        // Act
        OAuth2AuthenticationException other = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(codeRequest("code-1", "https://other.example.org/api")));
        OAuth2AuthenticationException notGranted = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(codeRequest("code-2", RESOURCE)));

        // Assert
        assertInvalidTarget(other);
        assertInvalidTarget(notGranted);
    }

    @Test
    @DisplayName("F-001 AC-12 refresh without or with the granted resource keeps the granted resource")
    void refreshWithoutOrWithTheGrantedResourceKeepsTheGrantedResource() {
        // Arrange
        OAuth2Authorization authorization = authorization("code-1", "refresh-1", RESOURCE);

        // Act
        Authentication without = assertDoesNotThrow(() -> underTest.authenticate(refreshRequest("refresh-1", null)));
        Authentication with = assertDoesNotThrow(() -> underTest.authenticate(refreshRequest("refresh-1", RESOURCE)));

        // Assert
        assertNull(without);
        assertNull(with);
        assertEquals(RESOURCE, ResourceBinding.grantedResource(authorization));
    }

    @Test
    @DisplayName("F-001 AC-13 refresh with another resource is invalid_target")
    void refreshWithAnotherResourceIsInvalidTarget() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        authorization("code-2", "refresh-2", null);

        // Act
        OAuth2AuthenticationException other = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(refreshRequest("refresh-1", "https://other.example.org/api")));
        OAuth2AuthenticationException notGranted = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(refreshRequest("refresh-2", RESOURCE)));

        // Assert
        assertInvalidTarget(other);
        assertInvalidTarget(notGranted);
    }

    @Test
    @DisplayName("F-001 AC-25 several resource parameters at the token endpoint are invalid_target")
    void severalResourceParametersAtTheTokenEndpointAreInvalidTarget() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        String[] several = {RESOURCE, RESOURCE};

        // Act
        OAuth2AuthenticationException code = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(codeRequest("code-1", several)));
        OAuth2AuthenticationException refresh = assertThrows(OAuth2AuthenticationException.class,
                () -> underTest.authenticate(refreshRequest("refresh-1", several)));

        // Assert
        assertInvalidTarget(code);
        assertInvalidTarget(refresh);
    }

    @Test
    @DisplayName("F-001 AC-11 leaves an unknown code to the provider that issues the token")
    void leavesAnUnknownCodeToTheIssuingProvider() {
        // Arrange
        // no authorization for the code: that is invalid_grant, answered by the provider behind this one

        // Act
        Authentication result = underTest.authenticate(codeRequest("unknown", RESOURCE));

        // Assert
        assertNull(result);
    }

    /** An issuing provider for both grants that counts its calls. */
    private final AtomicInteger issued = new AtomicInteger();

    private ProviderManager chainWithIssuer() {
        AuthenticationProvider issuer = new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                issued.incrementAndGet();
                return new TestingAuthenticationToken("issued", null);
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return OAuth2AuthorizationCodeAuthenticationToken.class.isAssignableFrom(authentication)
                        || OAuth2RefreshTokenAuthenticationToken.class.isAssignableFrom(authentication);
            }
        };
        return new ProviderManager(underTest.wrap(issuer));
    }

    @Test
    @DisplayName("F-001 AC-11 the provider chain refuses another resource and does not issue a token")
    void theChainRefusesAnotherResourceAtTheCodeExchange() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        authorization("code-2", "refresh-2", null);
        ProviderManager chain = chainWithIssuer();

        // Act
        OAuth2AuthenticationException other = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(codeRequest("code-1", "https://other.example.org/api")));
        OAuth2AuthenticationException notGranted = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(codeRequest("code-2", RESOURCE)));

        // Assert
        assertInvalidTarget(other);
        assertInvalidTarget(notGranted);
        assertEquals(0, issued.get());
    }

    @Test
    @DisplayName("F-001 AC-13 the provider chain refuses another resource and does not issue a token")
    void theChainRefusesAnotherResourceAtTheRefresh() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        authorization("code-2", "refresh-2", null);
        ProviderManager chain = chainWithIssuer();

        // Act
        OAuth2AuthenticationException other = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(refreshRequest("refresh-1", "https://other.example.org/api")));
        OAuth2AuthenticationException notGranted = assertThrows(OAuth2AuthenticationException.class,
                () -> chain.authenticate(refreshRequest("refresh-2", RESOURCE)));

        // Assert
        assertInvalidTarget(other);
        assertInvalidTarget(notGranted);
        assertEquals(0, issued.get());
    }

    @Test
    @DisplayName("F-001 AC-25 the provider chain refuses several resource parameters and does not issue a token")
    void theChainRefusesSeveralResourceParameters() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        ProviderManager chain = chainWithIssuer();
        String[] several = {RESOURCE, RESOURCE};

        // Act
        OAuth2AuthenticationException code = assertThrows(OAuth2AuthenticationException.class, () -> chain.authenticate(codeRequest("code-1", several)));
        OAuth2AuthenticationException refresh = assertThrows(OAuth2AuthenticationException.class, () -> chain.authenticate(refreshRequest("refresh-1", several)));

        // Assert
        assertInvalidTarget(code);
        assertInvalidTarget(refresh);
        assertEquals(0, issued.get());
    }

    @Test
    @DisplayName("F-001 AC-10 the provider chain issues for the granted resource, without resource, and answers an unknown code itself")
    void theChainIssuesForTheGrantedResourceAndLeavesUnknownCodesToTheIssuer() {
        // Arrange
        authorization("code-1", "refresh-1", RESOURCE);
        ProviderManager chain = chainWithIssuer();

        // Act
        chain.authenticate(codeRequest("code-1", RESOURCE));
        chain.authenticate(codeRequest("code-1", null));
        chain.authenticate(refreshRequest("refresh-1", RESOURCE));
        chain.authenticate(codeRequest("unknown", RESOURCE));

        // Assert
        assertEquals(4, issued.get());
    }

    @Test
    @DisplayName("F-001 AC-11 wraps exactly the providers of the code exchange and the refresh")
    void wrapsExactlyTheProvidersOfTheCodeExchangeAndTheRefresh() {
        // Arrange
        AuthenticationProvider code = new OAuth2AuthorizationCodeAuthenticationProvider(authorizations, (context) -> null);
        AuthenticationProvider refresh = new org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider(authorizations, (context) -> null);
        AuthenticationProvider other = new org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationProvider(authorizations, (context) -> null);
        List<AuthenticationProvider> providers = new java.util.ArrayList<>(List.of(code, refresh, other));

        // Act
        ResourceTokenRequestValidator.wrapAll(providers, authorizations);

        // Assert
        assertNotSame(code, providers.get(0));
        assertNotSame(refresh, providers.get(1));
        assertSame(other, providers.get(2));
        assertEquals(true, providers.get(0).supports(OAuth2AuthorizationCodeAuthenticationToken.class));
        assertEquals(true, providers.get(1).supports(OAuth2RefreshTokenAuthenticationToken.class));
    }
}
