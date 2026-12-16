package org.edu_sharing.spring.security.server.oauth2;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPNonceService;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.InMemoryReplayStore;
import org.mockito.Mockito;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.mockito.Mockito.when;

/**
 * The parts of the authorization server the exchange of a resource-bound access token needs, put together for a test (in the style of the fixture of
 * the delegated access): the token generator with the customizer of the repository, an in-memory authorization service, a client that may exchange
 * tokens of one resource, the client the subject tokens are issued to, and the token endpoint as it sees the request.
 */
final class ResourceExchangeFixture {

    static final String HOST = "repo.example.org";
    static final long NOW = 1_800_000_000L;
    static final String BASE_URL = "https://" + HOST;
    static final String REST_AUDIENCE = BASE_URL + "/edu-sharing/rest";
    static final String TOKEN_URL = BASE_URL + "/edu-sharing/oauth2server/token";
    static final String RESOURCE = "https://mcp.example.org/mcp";
    static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";
    static final String JWT_TYPE = "urn:ietf:params:oauth:token-type:jwt";
    static final String USER = "alice";

    /** The tool permissions a user has, by user name; every call is recorded. */
    final Map<String, Set<String>> toolPermissions = new HashMap<>();
    final java.util.List<String> toolPermissionChecks = new java.util.ArrayList<>();
    final InMemoryOAuth2AuthorizationService authorizationService = Mockito.spy(new InMemoryOAuth2AuthorizationService());
    final DPoPProofValidator proofValidator = new DPoPProofValidator(new InMemoryReplayStore(() -> NOW * 1000), ResourceExchangeFixture::home,
            new DPoPNonceService(new byte[]{1}, () -> NOW), () -> NOW);
    final OAuth2TokenGenerator<OAuth2Token> tokenGenerator;
    /** The client of the resource server: it may exchange the tokens issued for {@link #RESOURCE}. */
    final RegisteredClient exchanger = exchangingClient(ClientAuthenticationMethod.CLIENT_SECRET_BASIC, List.of(RESOURCE));
    /** The client the subject tokens are issued to (the client of a user of the resource server). */
    final RegisteredClient holder = RegisteredClient.withId("holder").clientId("holder")
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("https://client.example.org/callback")
            .clientSettings(ClientSettings.builder().setting(ResourceBinding.SETTING_RESOURCES, List.of(RESOURCE)).build())
            .scope("read").scope("mcp:write").build();

    ResourceExchangeFixture() {
        try {
            RSAKey signingKey = new RSAKeyGenerator(2048).keyID("as-key").generate();
            JwtGenerator jwtGenerator = new JwtGenerator(new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey))));
            ResourceAudienceTokenCustomizer repository = new ResourceAudienceTokenCustomizer();
            jwtGenerator.setJwtCustomizer(context -> {
                org.springframework.security.oauth2.jwt.Jwt proof = context.get(OAuth2TokenContext.DPOP_PROOF_KEY);
                if (proof != null) {
                    try {
                        // what Spring's own customizer does for a DPoP proof: cnf.jkt
                        JWK jwk = JWK.parse((Map<String, Object>) proof.getHeaders().get("jwk"));
                        context.getClaims().claim("cnf", Map.of("jkt", jwk.computeThumbprint().toString()));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                repository.customize(context);
            });
            tokenGenerator = new DelegatingOAuth2TokenGenerator(jwtGenerator, new OAuth2AccessTokenGenerator(), new OAuth2RefreshTokenGenerator());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return BASE_URL + "/edu-sharing";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().tokenEndpoint("/oauth2server/token").build();
            }
        });
        grant(USER, "TOOLPERMISSION_MCP", "TOOLPERMISSION_MCP_WRITE");
    }

    static void close() {
        AuthorizationServerContextHolder.resetContext();
    }

    static RegisteredClient exchangingClient(ClientAuthenticationMethod method, List<String> exchangeFrom) {
        RegisteredClient.Builder builder = RegisteredClient.withId("exchanger").clientId("exchanger")
                .clientAuthenticationMethod(method)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .clientSettings(ClientSettings.builder().setting(ResourceBinding.SETTING_EXCHANGE_FROM, exchangeFrom).build())
                // a long lifetime, the exchange must not take it over
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofHours(1)).build())
                .scope("read").scope("mcp:write").scope("other");
        if (method.equals(ClientAuthenticationMethod.PRIVATE_KEY_JWT)) {
            builder.clientSettings(ClientSettings.builder().jwkSetUrl("https://mcp.example.org/jwks")
                    .setting(ResourceBinding.SETTING_EXCHANGE_FROM, exchangeFrom).build());
        }
        return builder.build();
    }

    void grant(String user, String... permissions) {
        toolPermissions.put(user, new HashSet<>(List.of(permissions)));
    }

    ResourceTokenExchangeAuthenticationProvider provider() {
        return new ResourceTokenExchangeAuthenticationProvider(authorizationService, tokenGenerator, proofValidator, (user, permission) -> {
            toolPermissionChecks.add(user + ":" + permission);
            return toolPermissions.getOrDefault(user, Set.of()).contains(permission);
        }, () -> REST_AUDIENCE);
    }

    /** What the test changes about an otherwise valid subject token. */
    static final class Subject {
        String user = USER;
        Object audience = List.of(RESOURCE);
        Set<String> scopes = new LinkedHashSet<>(List.of("read", "mcp:write"));
        Instant issuedAt = Instant.now().minusSeconds(10);
        Instant expiresAt = Instant.now().plusSeconds(3000);
        boolean invalidated = false;
        String jkt;
        String tokenType = OAuth2AccessToken.TokenType.BEARER.getValue();
    }

    /** Saves the authorization of an access token as the code exchange of the holder would have, and returns it. */
    OAuth2Authorization subject(java.util.function.Consumer<Subject> change) {
        Subject spec = new Subject();
        change.accept(spec);
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", spec.user);
        claims.put("aud", spec.audience);
        claims.put("iss", BASE_URL + "/edu-sharing");
        if (spec.jkt != null) {
            claims.put("cnf", Map.of("jkt", spec.jkt));
        }
        OAuth2AccessToken token = new OAuth2AccessToken(
                spec.jkt == null ? OAuth2AccessToken.TokenType.BEARER : OAuth2AccessToken.TokenType.DPOP,
                "subject-" + UUID.randomUUID(), spec.issuedAt, spec.expiresAt, spec.scopes);
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(holder)
                .principalName(spec.user)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(spec.scopes)
                .attribute(Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated(spec.user, null, List.of()))
                .token(token, metadata -> {
                    metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims);
                    metadata.put(OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, spec.invalidated);
                })
                .build();
        authorizationService.save(authorization);
        Mockito.clearInvocations(authorizationService);
        return authorization;
    }

    OAuth2Authorization subject() {
        return subject(spec -> {
        });
    }

    OAuth2ClientAuthenticationToken principal(RegisteredClient client, ClientAuthenticationMethod method) {
        return new OAuth2ClientAuthenticationToken(client, method, "secret");
    }

    OAuth2ClientAuthenticationToken principal() {
        return principal(exchanger, ClientAuthenticationMethod.CLIENT_SECRET_BASIC);
    }

    /** A token exchange request as the token endpoint converts it. */
    static final class Request {
        OAuth2ClientAuthenticationToken principal;
        String subjectToken;
        String subjectTokenType = ACCESS_TOKEN_TYPE;
        String actorToken;
        String requestedTokenType = ACCESS_TOKEN_TYPE;
        Set<String> resources = Set.of();
        Set<String> audiences = Set.of();
        Set<String> scopes = Set.of();
        Map<String, Object> parameters = new HashMap<>();

        OAuth2TokenExchangeAuthenticationToken build() {
            return new OAuth2TokenExchangeAuthenticationToken(requestedTokenType, subjectToken, subjectTokenType, principal, actorToken,
                    actorToken == null ? null : ACCESS_TOKEN_TYPE, resources, audiences, scopes, parameters);
        }
    }

    OAuth2TokenExchangeAuthenticationToken exchange(OAuth2Authorization subject, java.util.function.Consumer<Request> change) {
        Request request = new Request();
        request.principal = principal();
        request.subjectToken = subject == null ? "unknown-token" : subject.getAccessToken().getToken().getTokenValue();
        change.accept(request);
        return request.build();
    }

    OAuth2TokenExchangeAuthenticationToken exchange(OAuth2Authorization subject) {
        return exchange(subject, request -> {
        });
    }

    static ECKey key() {
        try {
            return new ECKeyGenerator(Curve.P_256).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The parameters Spring's converter puts into the grant for a request with a DPoP proof. */
    static Map<String, Object> dpop(String proof) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("dpop_proof", proof);
        parameters.put("dpop_method", "POST");
        parameters.put("dpop_target_uri", TOKEN_URL);
        return parameters;
    }

    /** A DPoP proof of the key that is valid at {@link #NOW} for the token endpoint. */
    static String proof(ECKey key, String jti) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256).type(new JOSEObjectType("dpop+jwt")).jwk(key.toPublicJWK()).build();
            SignedJWT jwt = new SignedJWT(header, new JWTClaimsSet.Builder().jwtID(jti).claim("htm", "POST").claim("htu", TOKEN_URL)
                    .issueTime(new Date(NOW * 1000)).build());
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A home application whose host is {@link #HOST}. */
    static ApplicationInfo home() {
        ApplicationInfo home = Mockito.mock(ApplicationInfo.class, Mockito.CALLS_REAL_METHODS);
        when(home.getDomain()).thenReturn(HOST);
        when(home.getHostAliases()).thenReturn("");
        when(home.getAppId()).thenReturn("repo-app-1");
        return home;
    }
}
