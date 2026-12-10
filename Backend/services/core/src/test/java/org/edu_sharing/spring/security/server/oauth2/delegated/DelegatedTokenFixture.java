package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.edu_sharing.repository.server.tools.security.HomeRepositorySigner;
import org.edu_sharing.repository.server.tools.security.SigningTestVector;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.InMemoryOAuth2AuthorizationService;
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

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.edu_sharing.spring.security.server.oauth2.delegated.DPoPTestSupport.HOST;
import static org.edu_sharing.spring.security.server.oauth2.delegated.DPoPTestSupport.NOW;
import static org.edu_sharing.spring.security.server.oauth2.delegated.DPoPTestSupport.home;
import static org.edu_sharing.spring.security.server.oauth2.delegated.DPoPTestSupport.valid;

/**
 * The parts of the authorization server the token exchange and the refresh need, put together for a test: the token generator of the
 * authorization server (JWT with the customizers, as Spring builds it), an in-memory authorization service, the client of a connector and the
 * token endpoint as it sees the request.
 */
final class DelegatedTokenFixture {

    static final String TOKEN_URL = "https://" + HOST + "/edu-sharing/oauth2server/token";
    static final String JWT_TYPE = "urn:ietf:params:oauth:token-type:jwt";
    static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

    final HomeRepositorySigner signer = SigningTestVector.signer("SHA256withRSA");
    final ReplayStore replayStore = new InMemoryReplayStore(() -> NOW * 1000);
    final InMemoryOAuth2AuthorizationService authorizationService = new InMemoryOAuth2AuthorizationService();
    final DPoPProofValidator proofValidator = new DPoPProofValidator(replayStore, DPoPTestSupport::home,
            new DPoPNonceService(new byte[]{1}, () -> NOW), () -> NOW);
    final LaunchTokenVerifier launchVerifier = new LaunchTokenVerifier(signer, replayStore, () -> NOW);
    final OAuth2TokenGenerator<OAuth2Token> tokenGenerator;
    final RegisteredClient client = connectorClient();
    final OAuth2ClientAuthenticationToken clientPrincipal = new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.PRIVATE_KEY_JWT, "assertion");

    DelegatedTokenFixture() {
        try {
            RSAKey signingKey = new RSAKeyGenerator(2048).keyID("as-key").generate();
            JwtGenerator jwtGenerator = new JwtGenerator(new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey))));
            DelegatedAccessTokenCustomizer delegated = new DelegatedAccessTokenCustomizer();
            // what Spring's own customizer does for a DPoP proof: cnf.jkt
            jwtGenerator.setJwtCustomizer(context -> {
                com.nimbusds.jose.jwk.JWK jwk = null;
                org.springframework.security.oauth2.jwt.Jwt proof = context.get(OAuth2TokenContext.DPOP_PROOF_KEY);
                if (proof != null) {
                    try {
                        jwk = JWK.parse((Map<String, Object>) proof.getHeaders().get("jwk"));
                        context.getClaims().claim("cnf", Map.of("jkt", jwk.computeThumbprint().toString()));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                delegated.customize(context);
            });
            tokenGenerator = new DelegatingOAuth2TokenGenerator(jwtGenerator, new OAuth2AccessTokenGenerator(), new OAuth2RefreshTokenGenerator());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return "https://" + HOST + "/edu-sharing";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().tokenEndpoint("/oauth2server/token").build();
            }
        });
    }

    static void close() {
        AuthorizationServerContextHolder.resetContext();
    }

    static RegisteredClient connectorClient() {
        return RegisteredClient.withId("connector-1").clientId("connector-1")
                .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .clientSettings(ClientSettings.builder().jwkSetUrl("https://connector.example.org/jwks")
                        .tokenEndpointAuthenticationSigningAlgorithm(SignatureAlgorithm.ES256).build())
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(5)).reuseRefreshTokens(false).build())
                .build();
    }

    ConnectorLaunchTokenExchangeAuthenticationProvider exchangeProvider() {
        return new ConnectorLaunchTokenExchangeAuthenticationProvider(authorizationService, tokenGenerator, launchVerifier, proofValidator);
    }

    DelegatedRefreshTokenAuthenticationProvider refreshProvider() {
        return new DelegatedRefreshTokenAuthenticationProvider(authorizationService, tokenGenerator, proofValidator);
    }

    /** The parameters Spring's converter puts into the grant for a request with a DPoP proof. */
    static Map<String, Object> dpopParameters(ECKey key) {
        return dpopParameters(valid(key).withHtu(TOKEN_URL).jws());
    }

    static Map<String, Object> dpopParameters(String proof) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("dpop_proof", proof);
        parameters.put("dpop_method", "POST");
        parameters.put("dpop_target_uri", TOKEN_URL);
        return parameters;
    }

    OAuth2TokenExchangeAuthenticationToken exchange(OAuth2ClientAuthenticationToken principal, String subjectToken, String subjectTokenType,
                                                     String actorToken, Map<String, Object> parameters) {
        return new OAuth2TokenExchangeAuthenticationToken(ACCESS_TOKEN_TYPE, subjectToken, subjectTokenType, principal, actorToken,
                actorToken == null ? null : ACCESS_TOKEN_TYPE, null, null, Set.of(), parameters);
    }

    OAuth2TokenExchangeAuthenticationToken exchange(String launchToken, Map<String, Object> parameters) {
        return exchange(clientPrincipal, launchToken, JWT_TYPE, null, parameters);
    }

    static ECKey key() {
        return DPoPTestSupport.newKey();
    }

    static org.edu_sharing.repository.server.tools.ApplicationInfo homeInfo() {
        return home();
    }
}
