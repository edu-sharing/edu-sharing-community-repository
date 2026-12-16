package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAuthorization;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ResourceAudienceTokenCustomizerTest {

    private static final String RESOURCE = "https://mcp.example.org/mcp";

    private final ResourceAudienceTokenCustomizer underTest = new ResourceAudienceTokenCustomizer();

    private static RegisteredClient client(String clientId) {
        return RegisteredClient.withId(clientId)
                .clientId(clientId)
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://client.example.org/callback")
                .build();
    }

    private static OAuth2Authorization.Builder authorization(RegisteredClient client, String grantedResource) {
        OAuth2AuthorizationRequest.Builder request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri("https://repo.example.org/edu-sharing/oauth2server/authorize")
                .clientId(client.getClientId())
                .redirectUri("https://client.example.org/callback");
        if (grantedResource != null) {
            request.additionalParameters(Map.of(ResourceBinding.PARAMETER, grantedResource));
        }
        return OAuth2Authorization.withRegisteredClient(client)
                .principalName("alice")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .attribute(OAuth2AuthorizationRequest.class.getName(), request.build());
    }

    /** The claims as Spring prepares them: the audience is the client id. */
    private static JwtEncodingContext context(RegisteredClient client, OAuth2Authorization authorization, AuthorizationGrantType grantType) {
        return JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256), JwtClaimsSet.builder().audience(List.of(client.getClientId())))
                .registeredClient(client)
                .authorization(authorization)
                .tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .authorizationGrantType(grantType)
                .build();
    }

    private static List<String> audience(JwtEncodingContext context) {
        return context.getClaims().build().getAudience();
    }

    @Test
    @DisplayName("F-001 AC-14 sets aud to the granted resource only")
    void setsAudToTheGrantedResourceOnly() {
        // Arrange
        RegisteredClient client = client("mcp-client");
        JwtEncodingContext context = context(client, authorization(client, RESOURCE).build(), AuthorizationGrantType.AUTHORIZATION_CODE);

        // Act
        underTest.customize(context);

        // Assert
        assertEquals(List.of(RESOURCE), audience(context));
    }

    @Test
    @DisplayName("F-001 AC-15 sets the same aud on a refreshed access token")
    void setsTheSameAudOnARefreshedAccessToken() {
        // Arrange
        RegisteredClient client = client("mcp-client");
        OAuth2Authorization authorization = authorization(client, RESOURCE).build();
        JwtEncodingContext code = context(client, authorization, AuthorizationGrantType.AUTHORIZATION_CODE);
        JwtEncodingContext refresh = context(client, OAuth2Authorization.from(authorization).build(), AuthorizationGrantType.REFRESH_TOKEN);

        // Act
        underTest.customize(code);
        underTest.customize(refresh);

        // Assert
        assertEquals(audience(code), audience(refresh));
        assertEquals(List.of(RESOURCE), audience(refresh));
    }

    @Test
    @DisplayName("F-001 AC-16 leaves aud untouched without a granted resource")
    void leavesAudUntouchedWithoutAGrantedResource() {
        // Arrange
        RegisteredClient client = client("legacy-client");
        JwtEncodingContext context = context(client, authorization(client, null).build(), AuthorizationGrantType.AUTHORIZATION_CODE);

        // Act
        underTest.customize(context);

        // Assert
        assertEquals(List.of("legacy-client"), audience(context));
    }

    @Test
    @DisplayName("F-001 AC-17 sets aud and keeps node and actions of a delegated authorization")
    void setsAudAndKeepsNodeAndActionsOfADelegatedAuthorization() {
        // Arrange
        RegisteredClient client = client("mcp-client");
        OAuth2Authorization authorization = authorization(client, RESOURCE)
                .attribute(DelegatedAuthorization.ATTRIBUTE_JKT, "thumbprint")
                .attribute(DelegatedAuthorization.ATTRIBUTE_NODE, "node-1")
                .attribute(DelegatedAuthorization.ATTRIBUTE_ACTIONS, List.of("read", "write"))
                .build();
        JwtEncodingContext context = context(client, authorization, AuthorizationGrantType.AUTHORIZATION_CODE);

        // Act
        underTest.customize(context);

        // Assert
        JwtClaimsSet claims = context.getClaims().build();
        assertEquals(List.of(RESOURCE), claims.getAudience());
        assertEquals("node-1", claims.getClaimAsString("node"));
        assertEquals(List.of("read", "write"), claims.getClaimAsStringList("actions"));
    }

    @Test
    @DisplayName("F-001 AC-23 keeps the client id as aud for a connector token")
    void keepsTheClientIdAsAudForAConnectorToken() {
        // Arrange
        RegisteredClient connector = client("connector-1");
        OAuth2Authorization authorization = authorization(connector, null)
                .attribute(DelegatedAuthorization.ATTRIBUTE_JKT, "thumbprint")
                .attribute(DelegatedAuthorization.ATTRIBUTE_NODE, "node-1")
                .attribute(DelegatedAuthorization.ATTRIBUTE_ACTIONS, List.of("read"))
                .build();
        JwtEncodingContext context = context(connector, authorization, AuthorizationGrantType.TOKEN_EXCHANGE);

        // Act
        underTest.customize(context);

        // Assert
        JwtClaimsSet claims = context.getClaims().build();
        assertEquals(List.of("connector-1"), claims.getAudience());
        assertEquals("node-1", claims.getClaimAsString("node"));
        assertFalse(claims.getAudience().contains(RESOURCE));
    }
}
