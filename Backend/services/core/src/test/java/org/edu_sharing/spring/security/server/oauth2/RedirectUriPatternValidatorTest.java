package org.edu_sharing.spring.security.server.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedirectUriPatternValidatorTest {

    private static final String CHROMIUM_PATTERN = "https://*.chromiumapp.org/";

    @ParameterizedTest
    @CsvSource({
            // chrome, published extension
            "https://*.chromiumapp.org/,        https://abcdefghijklmnopabcdefghijklmnop.chromiumapp.org/",
            // firefox, uuid generated per installation
            "https://*.extensions.allizom.org/, https://1f2e3d4c-aaaa-bbbb-cccc-ddddeeeeffff.extensions.allizom.org/",
            // whole host as wildcard
            "chrome-extension://*/oauth,        chrome-extension://abcdefghij/oauth",
            // path beyond the host
            "https://*.chromiumapp.org/callback, https://abc.chromiumapp.org/callback",
            // wildcard inside a path segment
            "https://plugin.example.org/cb/*,   https://plugin.example.org/cb/instance1",
            // hosts are case insensitive
            "https://*.chromiumapp.org/,        HTTPS://ABC.CHROMIUMAPP.ORG/",
    })
    void matchesConfiguredPattern(String pattern, String requestedRedirectUri) {
        assertTrue(RedirectUriPatternValidator.matches(pattern, requestedRedirectUri));
    }

    @DisplayName("a * never crosses a component boundary")
    @ParameterizedTest
    @ValueSource(strings = {
            // the registered host must not end up somewhere in the path of an attacker controlled host
            "https://evil.org/x.chromiumapp.org/",
            // one wildcard is one label, not a whole subdomain tree
            "https://a.b.chromiumapp.org/",
            // suffix rather than subdomain
            "https://abc.chromiumapp.org.evil.org/",
            // the wildcard has to match at least something
            "https://chromiumapp.org/",
            // scheme, port, path and query are all matched exactly
            "http://abc.chromiumapp.org/",
            "https://abc.chromiumapp.org:8443/",
            "https://abc.chromiumapp.org/deeper/path",
            "https://abc.chromiumapp.org/?next=https://evil.org",
            "https://abc.chromiumapp.org",
            // a redirect uri must not carry a fragment
            "https://abc.chromiumapp.org/#/x",
            // user info keeps the host but changes what the url looks like to a user
            "https://evil.org@abc.chromiumapp.org/",
            // the pattern itself must not be usable as a redirect uri
            "https://*.chromiumapp.org/",
    })
    void doesNotMatchConfiguredPattern(String requestedRedirectUri) {
        assertFalse(RedirectUriPatternValidator.matches(CHROMIUM_PATTERN, requestedRedirectUri));
    }

    @DisplayName("a pattern without a wildcard still has to match exactly")
    @ParameterizedTest
    @CsvSource({
            "https://plugin.example.org/cb, https://plugin.example.org/cb,     true",
            "https://plugin.example.org/cb, https://plugin.example.org/cb/sub, false",
            "https://plugin.example.org/cb, https://plugin.example.org/,       false",
    })
    void matchesLiteralPattern(String pattern, String requestedRedirectUri, boolean expected) {
        assertEquals(expected, RedirectUriPatternValidator.matches(pattern, requestedRedirectUri));
    }

    /**
     * Setting a validator on the provider replaces the composition spring security built in its own
     * init, so the rule it adds while openid connect is disabled has to be carried along. Losing it means
     * a client asking for openid silently gets an access token and no id_token.
     */
    @Test
    @DisplayName("the openid scope stays rejected while openid connect is disabled")
    void rejectsOpenidScope() {
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator =
                RedirectUriPatternValidator.authorizationEndpointValidator();

        OAuth2AuthorizationCodeRequestAuthenticationException e = assertThrows(
                OAuth2AuthorizationCodeRequestAuthenticationException.class,
                () -> validator.accept(context(Set.of(OidcScopes.OPENID, "profile"))));

        assertEquals(OAuth2ErrorCodes.INVALID_SCOPE, e.getError().getErrorCode());
    }

    @Test
    @DisplayName("a request matching a pattern passes the whole composed validator")
    void acceptsPatternMatchWithoutOpenidScope() {
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator =
                RedirectUriPatternValidator.authorizationEndpointValidator();

        assertDoesNotThrow(() -> validator.accept(context(Set.of("profile"))));
    }

    /**
     * a public client whose redirect uri is only covered by a pattern, asking for the given scopes with
     * the redirect uri a chrome extension actually sends
     */
    private OAuth2AuthorizationCodeRequestAuthenticationContext context(Set<String> requestedScopes) {
        String requestedRedirectUri = "https://bdpcahnkimdbloipcandiohimejodhmk.chromiumapp.org/";
        RegisteredClient registeredClient = RegisteredClient.withId("browser-plugin")
                .clientId("browser-plugin")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(RedirectUriPatternValidator.PATTERN_ONLY_REDIRECT_URI)
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .setting(RedirectUriPatternValidator.SETTING_REDIRECT_URI_PATTERNS,
                                List.of(CHROMIUM_PATTERN))
                        .build())
                .scope(OidcScopes.OPENID)
                .scope("profile")
                .build();
        OAuth2AuthorizationCodeRequestAuthenticationToken authentication =
                new OAuth2AuthorizationCodeRequestAuthenticationToken("/oauth2server/authorize", "browser-plugin",
                        new TestingAuthenticationToken("admin", null), requestedRedirectUri, "state",
                        requestedScopes, null);
        return OAuth2AuthorizationCodeRequestAuthenticationContext.with(authentication)
                .registeredClient(registeredClient)
                .build();
    }

    private static final String RESOURCE = "https://mcp.example.org/mcp";
    private static final String CALLBACK = "https://client.example.org/callback";

    /** A client with a plain registered redirect uri, with the given resources, and a request carrying the given additional parameters. */
    private static OAuth2AuthorizationCodeRequestAuthenticationContext resourceContext(List<String> clientResources, Map<String, Object> parameters) {
        ClientSettings.Builder settings = ClientSettings.builder().requireProofKey(true);
        if (!clientResources.isEmpty()) {
            settings.setting(ResourceBinding.SETTING_RESOURCES, clientResources);
        }
        RegisteredClient registeredClient = RegisteredClient.withId("mcp-client")
                .clientId("mcp-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(CALLBACK)
                .clientSettings(settings.build())
                .scope("profile")
                .build();
        OAuth2AuthorizationCodeRequestAuthenticationToken authentication =
                new OAuth2AuthorizationCodeRequestAuthenticationToken("/oauth2server/authorize", "mcp-client",
                        new TestingAuthenticationToken("admin", null), CALLBACK, "state", Set.of("profile"), parameters);
        return OAuth2AuthorizationCodeRequestAuthenticationContext.with(authentication).registeredClient(registeredClient).build();
    }

    private static Map<String, Object> resourceParameter(Object value) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put(ResourceBinding.PARAMETER, value);
        return parameters;
    }

    private static void assertInvalidTarget(OAuth2AuthorizationCodeRequestAuthenticationException e) {
        assertEquals("invalid_target", e.getError().getErrorCode());
        // delivered to the validated redirect uri, like the errors of Spring
        assertEquals(CALLBACK, e.getAuthorizationCodeRequestAuthentication().getRedirectUri());
    }

    @Test
    @DisplayName("F-001 AC-4 accepts a resource that is listed for the client")
    void acceptsAResourceThatIsListedForTheClient() {
        // Arrange
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator = RedirectUriPatternValidator.authorizationEndpointValidator();
        OAuth2AuthorizationCodeRequestAuthenticationContext context =
                resourceContext(List.of("https://other.example.org/api", RESOURCE), resourceParameter(RESOURCE));

        // Act
        // Assert
        assertDoesNotThrow(() -> validator.accept(context));
        // the resource stays with the authorization request, which spring builds from these parameters
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        assertEquals(RESOURCE, request.getAdditionalParameters().get(ResourceBinding.PARAMETER));
    }

    @Test
    @DisplayName("F-001 AC-4 keeps the resource with the stored authorization request")
    void keepsTheResourceWithTheStoredAuthorizationRequest() {
        // Arrange
        RegisteredClient client = RegisteredClient.withId("mcp-client")
                .clientId("mcp-client")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(CALLBACK)
                .clientSettings(ClientSettings.builder().requireProofKey(true)
                        .setting(ResourceBinding.SETTING_RESOURCES, List.of(RESOURCE)).build())
                .scope("profile")
                .build();
        org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService authorizations =
                new org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService();
        org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider provider =
                new org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider(
                        new org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository(client), authorizations,
                        new org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationConsentService());
        provider.setAuthenticationValidator(RedirectUriPatternValidator.authorizationEndpointValidator());
        Map<String, Object> parameters = resourceParameter(RESOURCE);
        parameters.put("code_challenge", "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
        parameters.put("code_challenge_method", "S256");
        TestingAuthenticationToken principal = new TestingAuthenticationToken("admin", null, "ROLE_USER");
        principal.setAuthenticated(true);
        OAuth2AuthorizationCodeRequestAuthenticationToken request = new OAuth2AuthorizationCodeRequestAuthenticationToken(
                "/oauth2server/authorize", "mcp-client", principal, CALLBACK, "state", Set.of("profile"), parameters);

        org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder.setContext(
                new org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext() {
                    @Override
                    public String getIssuer() {
                        return "https://repo.example.org/edu-sharing";
                    }

                    @Override
                    public org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings getAuthorizationServerSettings() {
                        return org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings.builder().build();
                    }
                });

        // Act
        OAuth2AuthorizationCodeRequestAuthenticationToken result;
        try {
            result = (OAuth2AuthorizationCodeRequestAuthenticationToken) provider.authenticate(request);
        } finally {
            org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder.resetContext();
        }
        org.springframework.security.oauth2.server.authorization.OAuth2Authorization stored =
                authorizations.findByToken(result.getAuthorizationCode().getTokenValue(),
                        new org.springframework.security.oauth2.server.authorization.OAuth2TokenType("code"));

        // Assert
        assertNotNull(stored);
        assertEquals(RESOURCE, ResourceBinding.grantedResource(stored));
    }

    @Test
    @DisplayName("F-001 AC-5 rejects a missing resource with invalid_target for a client with resources")
    void rejectsAMissingResourceForAClientWithResources() {
        // Arrange
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator = RedirectUriPatternValidator.authorizationEndpointValidator();
        OAuth2AuthorizationCodeRequestAuthenticationContext context = resourceContext(List.of(RESOURCE), new HashMap<>());

        // Act
        OAuth2AuthorizationCodeRequestAuthenticationException e =
                assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class, () -> validator.accept(context));

        // Assert
        assertInvalidTarget(e);
    }

    @Test
    @DisplayName("F-001 AC-6 rejects an unlisted resource with invalid_target")
    void rejectsAnUnlistedResource() {
        // Arrange
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator = RedirectUriPatternValidator.authorizationEndpointValidator();
        // exact string comparison: no normalisation of the case or of a trailing slash
        List<String> unlisted = List.of("https://other.example.org/api", RESOURCE + "/", "HTTPS://mcp.example.org/mcp", "");

        // Act
        // Assert
        for (String resource : unlisted) {
            OAuth2AuthorizationCodeRequestAuthenticationException e = assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class,
                    () -> validator.accept(resourceContext(List.of(RESOURCE), resourceParameter(resource))));
            assertInvalidTarget(e);
        }
    }

    @Test
    @DisplayName("F-001 AC-7 rejects a resource with invalid_target for a client without resources")
    void rejectsAResourceForAClientWithoutResources() {
        // Arrange
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator = RedirectUriPatternValidator.authorizationEndpointValidator();
        OAuth2AuthorizationCodeRequestAuthenticationContext context = resourceContext(List.of(), resourceParameter(RESOURCE));

        // Act
        OAuth2AuthorizationCodeRequestAuthenticationException e =
                assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class, () -> validator.accept(context));

        // Assert
        assertInvalidTarget(e);
    }

    @Test
    @DisplayName("F-001 AC-8 validates a client without resources and without resource as before")
    void validatesAClientWithoutResourcesAndWithoutResourceAsBefore() {
        // Arrange
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator = RedirectUriPatternValidator.authorizationEndpointValidator();
        OAuth2AuthorizationCodeRequestAuthenticationContext valid = resourceContext(List.of(), new HashMap<>());

        // Act
        // Assert
        assertDoesNotThrow(() -> validator.accept(valid));
        // the rules of before stay: the pattern only context rejects the openid scope, a foreign redirect uri is still refused
        OAuth2AuthorizationCodeRequestAuthenticationException openid = assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class,
                () -> validator.accept(context(Set.of(OidcScopes.OPENID, "profile"))));
        assertEquals(OAuth2ErrorCodes.INVALID_SCOPE, openid.getError().getErrorCode());
        OAuth2AuthorizationCodeRequestAuthenticationToken foreign = new OAuth2AuthorizationCodeRequestAuthenticationToken(
                "/oauth2server/authorize", "mcp-client", new TestingAuthenticationToken("admin", null),
                "https://evil.example.org/callback", "state", Set.of("profile"), new HashMap<>());
        OAuth2AuthorizationCodeRequestAuthenticationContext foreignContext = OAuth2AuthorizationCodeRequestAuthenticationContext.with(foreign)
                .registeredClient(valid.getRegisteredClient()).build();
        OAuth2AuthorizationCodeRequestAuthenticationException redirect = assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class,
                () -> validator.accept(foreignContext));
        assertEquals(OAuth2ErrorCodes.INVALID_REQUEST, redirect.getError().getErrorCode());
    }

    @Test
    @DisplayName("F-001 AC-24 rejects several resource parameters with invalid_target")
    void rejectsSeveralResourceParameters() {
        // Arrange
        Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> validator = RedirectUriPatternValidator.authorizationEndpointValidator();
        OAuth2AuthorizationCodeRequestAuthenticationContext listed = resourceContext(List.of(RESOURCE, "https://other.example.org/api"),
                resourceParameter(new String[]{RESOURCE, "https://other.example.org/api"}));
        OAuth2AuthorizationCodeRequestAuthenticationContext unlisted = resourceContext(List.of(),
                resourceParameter(new String[]{RESOURCE, RESOURCE}));

        // Act
        OAuth2AuthorizationCodeRequestAuthenticationException first =
                assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class, () -> validator.accept(listed));
        OAuth2AuthorizationCodeRequestAuthenticationException second =
                assertThrows(OAuth2AuthorizationCodeRequestAuthenticationException.class, () -> validator.accept(unlisted));

        // Assert
        assertInvalidTarget(first);
        assertInvalidTarget(second);
    }
}
