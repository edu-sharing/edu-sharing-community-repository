package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.repo.transaction.RetryingTransactionHelper.RetryingTransactionCallback;
import org.edu_sharing.spring.security.basic.EduSharingPrincipal;
import org.edu_sharing.spring.security.server.oauth2.ClientSources;
import org.edu_sharing.spring.security.server.oauth2.CompositeRegisteredClientRepository;
import org.edu_sharing.spring.security.server.oauth2.OAuth2AuthorizationServerConfig;
import org.edu_sharing.spring.security.server.oauth2.ResourceAudienceTokenCustomizer;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.edu_sharing.spring.security.server.oauth2.PublicClientRefreshTokenAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.InMemoryReplayStore;
import org.edu_sharing.spring.security.server.oauth2.delegated.LaunchTokenVerifier;
import org.edu_sharing.spring.security.server.oauth2.persistence.AlfrescoOAuth2AuthorizationService;
import org.edu_sharing.spring.security.server.oauth2.persistence.OAuth2PersistenceTestDatabase;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.authentication.ClientSecretAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.JwtClientAssertionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.PublicClientAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2RefreshTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The authorization server as the flow tests of the client id metadata documents need it: the provider chains built as in
 * {@link OAuth2AuthorizationServerConfig} (client authentication and token endpoint), the real authorization service on an in-memory database,
 * a client repository of one static client and one client of a synthetic document (the store is a stub, the fetcher is tested elsewhere), a
 * token generator and a clock that runs from the real time plus an offset the test sets.
 */
final class CimdFlowFixture implements AutoCloseable {

    static final String ISSUER = "https://repo.example.org/edu-sharing";
    static final String REST_AUDIENCE = ISSUER + "/rest";
    static final String CLIENT_ID = "https://client.example.org/oauth/client.json";
    static final String CALLBACK = "https://client.example.org/callback";
    static final String RESOURCE = "https://mcp.example.org/mcp";
    static final String USER = "alice";
    static final String VERIFIER = "a-code-verifier-of-at-least-forty-three-characters-0123456789";
    static final ClientAuthenticationMethod JWT_BEARER =
            new ClientAuthenticationMethod("urn:ietf:params:oauth:client-assertion-type:jwt-bearer");

    final OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
    final JdbcTemplate jdbc = database.jdbcTemplate();
    final AtomicReference<Duration> offset = new AtomicReference<>(Duration.ZERO);
    final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(offset.get());
        }
    };
    final AtomicReference<Duration> refreshTokenMaxAge = new AtomicReference<>(Duration.ofDays(30));
    final ECKey clientKey;
    final ClientIdMetadataDocumentStore store = Mockito.mock(ClientIdMetadataDocumentStore.class);
    final AtomicReference<Optional<ClientIdMetadataDocument>> document = new AtomicReference<>();
    final RegisteredClient staticClient;
    /** The sources as the test left them: the allow-list can be replaced like a refresh of the configuration does. */
    final AtomicReference<ClientSources> current = new AtomicReference<>();
    final ClientSources sources = new ClientSources() {
        @Override
        public RegisteredClientRepository staticClients() {
            return current.get().staticClients();
        }

        @Override
        public ClientIdMetadataRegisteredClientRepository clientIdMetadataClients() {
            return current.get().clientIdMetadataClients();
        }

        @Override
        public void save(RegisteredClient registeredClient) {
            current.get().save(registeredClient);
        }

        @Override
        public RegisteredClient findById(String id) {
            return current.get().findById(id);
        }

        @Override
        public RegisteredClient findByClientId(String clientId) {
            return current.get().findByClientId(clientId);
        }
    };
    final AlfrescoOAuth2AuthorizationService authorizations;
    final OAuth2TokenGenerator<OAuth2Token> tokenGenerator;
    final ProviderManager clientAuthentication;
    final ProviderManager tokenEndpoint;

    CimdFlowFixture() {
        database.initializeSchema();
        try {
            clientKey = new ECKeyGenerator(Curve.P_256).keyID("client-key").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        document.set(Optional.of(document(Set.of(ClientAuthenticationMethod.NONE), Set.of("authorization_code", "refresh_token"))));
        Mockito.when(store.resolve(CLIENT_ID)).thenAnswer(invocation -> document.get());
        staticClient = RegisteredClient.withId("static").clientId("static")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .clientSecret("{noop}secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .redirectUri("https://static.example.org/callback")
                .clientSettings(ClientSettings.builder().setting(ResourceBinding.SETTING_EXCHANGE_FROM, List.of(RESOURCE)).build())
                .scope("mcp").build();
        allowClient(true);

        RetryingTransactionHelper transactions = Mockito.mock(RetryingTransactionHelper.class);
        Mockito.when(transactions.doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any()))
                .thenAnswer(invocation -> invocation.<RetryingTransactionCallback<Object>>getArgument(0).execute());
        authorizations = new AlfrescoOAuth2AuthorizationService(jdbc, sources, transactions);

        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return ISSUER;
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().build();
            }
        });
        tokenGenerator = tokenGenerator();
        clientAuthentication = new ProviderManager(clientAuthenticationProviders());
        tokenEndpoint = new ProviderManager(tokenEndpointProviders());
    }

    /** The document of the client as the validator would have accepted it. */
    ClientIdMetadataDocument document(Set<ClientAuthenticationMethod> methods, Set<String> grantTypes) {
        return new ClientIdMetadataDocument(CLIENT_ID, "Example client", List.of(CALLBACK), grantTypes, methods,
                new JWKSet(clientKey.toPublicJWK()), null);
    }

    /** Puts the client on the allow-list again (true) or takes it off, as a refresh of the configuration after a change of the list would. */
    void allowClient(boolean allowed) {
        OAuth2Config.Entry entry = new OAuth2Config.Entry();
        entry.setClientId(CLIENT_ID);
        entry.setResources(List.of(RESOURCE));
        entry.setScopes(List.of("mcp"));
        ClientIdMetadataConfig config = ClientIdMetadataConfig.of(allowed ? List.of(entry) : List.of(), ISSUER, REST_AUDIENCE);
        current.set(new CompositeRegisteredClientRepository(new InMemoryRegisteredClientRepository(staticClient),
                List.of(new ClientIdMetadataRegisteredClientRepository(config, store))));
    }

    private OAuth2TokenGenerator<OAuth2Token> tokenGenerator() {
        try {
            RSAKey signingKey = new RSAKeyGenerator(2048).keyID("as-key").generate();
            JwtGenerator jwtGenerator = new JwtGenerator(new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signingKey))));
            jwtGenerator.setJwtCustomizer(new ResourceAudienceTokenCustomizer());
            return new DelegatingOAuth2TokenGenerator(jwtGenerator, new OAuth2AccessTokenGenerator(), new OAuth2RefreshTokenGenerator());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<AuthenticationProvider> clientAuthenticationProviders() {
        JwtClientAssertionAuthenticationProvider assertions = new JwtClientAssertionAuthenticationProvider(sources, authorizations);
        assertions.setJwtDecoderFactory(OAuth2AuthorizationServerConfig.clientAssertionDecoderFactory(new InMemoryReplayStore()));
        // the order of the token endpoint: the refresh of a public client in front of Spring's providers
        return List.of(new PublicClientRefreshTokenAuthenticationProvider(sources), new PublicClientAuthenticationProvider(sources, authorizations),
                new ClientSecretAuthenticationProvider(sources, authorizations), assertions,
                new ClientIdMetadataUnresolvableRefreshAuthenticationProvider(sources));
    }

    private List<AuthenticationProvider> tokenEndpointProviders() {
        List<AuthenticationProvider> providers = new ArrayList<>();
        providers.add(new OAuth2AuthorizationCodeAuthenticationProvider(authorizations, tokenGenerator));
        providers.add(new OAuth2RefreshTokenAuthenticationProvider(authorizations, tokenGenerator));
        providers.add(new OAuth2TokenExchangeAuthenticationProvider(authorizations, tokenGenerator));
        OAuth2AuthorizationServerConfig.tokenEndpointProviders(providers, tokenGenerator, authorizations, Mockito.mock(DPoPProofValidator.class),
                Mockito.mock(LaunchTokenVerifier.class), (user, permission) -> true, () -> REST_AUDIENCE, refreshTokenMaxAge::get, clock);
        return providers;
    }

    RegisteredClient client() {
        return sources.findByClientId(CLIENT_ID);
    }

    static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Saves the authorization the authorization endpoint leaves behind after the consent: the authorization request with the resource and the
     * PKCE challenge, the user and an authorization code, issued now.
     */
    OAuth2Authorization authorize(String code) {
        return authorize(code, Map.of(ResourceBinding.PARAMETER, RESOURCE));
    }

    OAuth2Authorization authorize(String code, Map<String, Object> requestParameters) {
        Map<String, Object> parameters = new HashMap<>(requestParameters);
        parameters.put("code_challenge", challenge(VERIFIER));
        parameters.put("code_challenge_method", "S256");
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(ISSUER + "/oauth2server/authorize").clientId(CLIENT_ID).redirectUri(CALLBACK)
                .scopes(Set.of("mcp")).state("state").additionalParameters(parameters).build();
        Instant now = Instant.now();
        OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client())
                .principalName(USER)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizedScopes(Set.of("mcp"))
                .attribute(OAuth2AuthorizationRequest.class.getName(), request)
                .attribute(Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated(
                        new EduSharingPrincipal(USER, List.of(), null, (java.io.Serializable) null), null, List.of()))
                .token(new OAuth2AuthorizationCode(code, now, now.plusSeconds(300)))
                .build();
        authorizations.save(authorization);
        return authorization;
    }

    /** The request of a public client for the code exchange, authenticated by the client authentication providers. */
    OAuth2ClientAuthenticationToken authenticatePublicClient(String code, String verifier) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put(OAuth2ParameterNames.GRANT_TYPE, AuthorizationGrantType.AUTHORIZATION_CODE.getValue());
        parameters.put(OAuth2ParameterNames.CODE, code);
        if (verifier != null) {
            parameters.put(org.springframework.security.oauth2.core.endpoint.PkceParameterNames.CODE_VERIFIER, verifier);
        }
        return (OAuth2ClientAuthenticationToken) clientAuthentication.authenticate(
                new OAuth2ClientAuthenticationToken(CLIENT_ID, ClientAuthenticationMethod.NONE, null, parameters));
    }

    /** The request of a public client for a refresh, authenticated by the client authentication providers. */
    OAuth2ClientAuthenticationToken authenticateForRefresh(String clientId) {
        return (OAuth2ClientAuthenticationToken) clientAuthentication.authenticate(new OAuth2ClientAuthenticationToken(clientId,
                ClientAuthenticationMethod.NONE, null, Map.of(OAuth2ParameterNames.GRANT_TYPE, AuthorizationGrantType.REFRESH_TOKEN.getValue())));
    }

    OAuth2AccessTokenAuthenticationToken exchangeCode(OAuth2ClientAuthenticationToken client, String code, Map<String, Object> parameters) {
        return (OAuth2AccessTokenAuthenticationToken) tokenEndpoint.authenticate(
                new OAuth2AuthorizationCodeAuthenticationToken(code, client, CALLBACK, parameters));
    }

    OAuth2AccessTokenAuthenticationToken exchangeCode(String code) {
        return exchangeCode(authenticatePublicClient(code, VERIFIER), code, Map.of(ResourceBinding.PARAMETER, RESOURCE));
    }

    OAuth2AccessTokenAuthenticationToken refresh(OAuth2ClientAuthenticationToken client, String refreshToken, Map<String, Object> parameters) {
        return (OAuth2AccessTokenAuthenticationToken) tokenEndpoint.authenticate(
                new OAuth2RefreshTokenAuthenticationToken(refreshToken, client, Set.of(), parameters));
    }

    OAuth2AccessTokenAuthenticationToken refresh(String refreshToken) {
        return refresh(authenticateForRefresh(CLIENT_ID), refreshToken, Map.of(ResourceBinding.PARAMETER, RESOURCE));
    }

    /** A client assertion (RFC 7523) of the client, signed with the key of its document unless another key is given. */
    String assertion(ECKey key) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(CLIENT_ID).subject(CLIENT_ID).audience(ISSUER).jwtID(UUID.randomUUID().toString())
                    .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60))).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(key.getKeyID()).build(), claims);
            jwt.sign(new ECDSASigner(key));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The error code of an {@link OAuth2AuthenticationException}. */
    static String errorOf(OAuth2AuthenticationException exception) {
        return exception.getError().getErrorCode();
    }

    int authorizationCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM oauth2_authorization", Integer.class);
    }

    Authentication principalOf(RegisteredClient client, ClientAuthenticationMethod method, Object credentials) {
        return new OAuth2ClientAuthenticationToken(client, method, credentials);
    }

    @Override
    public void close() {
        AuthorizationServerContextHolder.resetContext();
    }
}
