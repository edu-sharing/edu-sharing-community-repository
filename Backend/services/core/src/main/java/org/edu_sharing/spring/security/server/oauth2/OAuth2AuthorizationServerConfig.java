package org.edu_sharing.spring.security.server.oauth2;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.conditions.ConditionalOnProperty;
import org.edu_sharing.spring.scope.refresh.annotations.RefreshScope;
import org.edu_sharing.spring.security.basic.GuestCleanupFilter;
import org.edu_sharing.spring.security.context.SecurityContextStrategySwitchFilter;
import org.edu_sharing.spring.security.oauth2.SecurityConfigurationOAuth2;
import org.edu_sharing.spring.security.saml2.SecurityConfigurationSaml;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataAuthorizationRequestConverter;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataClientAssertionDecoderFactory;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataUnresolvableRefreshAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientMapper;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientRepository;
import org.edu_sharing.spring.security.server.oauth2.delegated.ConnectorLaunchTokenExchangeAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedRefreshTokenAuthenticationProvider;
import org.edu_sharing.spring.security.server.oauth2.delegated.LaunchTokenVerifier;
import org.edu_sharing.spring.security.server.oauth2.delegated.ReplayStore;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.apache.commons.lang3.StringUtils;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.server.authorization.authentication.JwtClientAssertionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.JwtClientAssertionDecoderFactory;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcherEntry;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

@Slf4j
@Configuration
@ConditionalOnProperty(name = OAuth2ConfigService.CONFIG_PATH + ".enabled", havingValue = "true")
@EnableWebSecurity()
public class OAuth2AuthorizationServerConfig {

    @Autowired
    OAuth2ConfigService oAuth2ConfigService;


    @Autowired
    Environment env;

    /** The store of the Client ID Metadata Documents (F-005), a bean of its own so that it survives a refresh of the client repository; null without it. */
    @Autowired(required = false)
    ClientIdMetadataDocumentStore clientIdMetadataDocumentStore;

    @Bean
    //@Order(1)
    public SecurityFilterChain authServerSecurityFilterChain(HttpSecurity http, LoginUrlAuthenticationEntryPoint loginUrlAuthenticationEntryPoint, GuestCleanupFilter guestCleanupFilter, ClientSources registeredClientRepository,
                                                          ReplayStore replayStore, DPoPProofValidator dPoPProofValidator, LaunchTokenVerifier launchTokenVerifier) throws Exception {
        log.info("SecurityFilterChain server oauth2 config");


        OAuth2AuthorizationServerConfigurer authorizationServerConfigurer =
                new OAuth2AuthorizationServerConfigurer();

        /*authorizationServerConfigurer
                .oidc(Customizer.withDefaults())
                .deviceAuthorizationEndpoint(Customizer.withDefaults());*/
        http.addFilterBefore(new SecurityContextStrategySwitchFilter(), org.springframework.security.web.context.SecurityContextHolderFilter.class);

        // in front of every endpoint filter: answers a failure to read, store or remove an authorization or a consent (F-008 AC-20 to AC-26)
        http.addFilterAfter(new StorageFailureFilter(), org.springframework.security.web.context.SecurityContextHolderFilter.class);
        http
                .addFilterAfter(guestCleanupFilter, org.springframework.security.web.context.SecurityContextHolderFilter.class)
                .securityMatcher(new OrRequestMatcher(authorizationServerConfigurer.getEndpointsMatcher(),
                        PathPatternRequestMatcher.withDefaults().matcher("/rest/authentication/v1/oauth2consent"),
                        PathPatternRequestMatcher.withDefaults().matcher("/components/oauth2consent")))
                .authorizeHttpRequests(auth -> auth
                        .anyRequest().authenticated())
                .csrf(csrf -> csrf.ignoringRequestMatchers(authorizationServerConfigurer.getEndpointsMatcher()))
                // only the endpoints a browser is sent to may answer with a redirect to the login page.
                // the machine endpoints - token, revoke, introspect - must answer with an oauth2 error,
                // otherwise a client sees an html login page instead of a json error and every failure
                // looks the same. spring registers an HttpStatusEntryPoint for them itself, but an
                // explicitly set entry point wins unconditionally over those mappings, see
                // ExceptionHandlingConfigurer.getAuthenticationEntryPoint
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint(loginUrlAuthenticationEntryPoint)))
                .with(authorizationServerConfigurer, Customizer.withDefaults());
        http.getConfigurer(OAuth2AuthorizationServerConfigurer.class)
                .deviceAuthorizationEndpoint(d -> d.verificationUri("/oauth2server/device_verification"))
                .deviceVerificationEndpoint(v -> v
                        .deviceVerificationResponseHandler(new SimpleUrlAuthenticationSuccessHandler("/components/login?device_verification_success=true"))
                )
                .authorizationEndpoint(a -> a
                        .consentPage("/rest/authentication/v1/oauth2consent")
                        // the scopes of a client of a client metadata document, and the log of an unlisted client id (F-005 AC-32, AC-58)
                        .authorizationRequestConverters(converters -> converters.replaceAll(converter ->
                                new ClientIdMetadataAuthorizationRequestConverter(converter, registeredClientRepository, Clock.systemUTC())))
                        // iss in every redirect (RFC 9207, F-005 AC-34 to AC-36), the error page for a request that cannot be redirected
                        .authorizationResponseHandler(AuthorizationResponseHandlers.success())
                        .errorResponseHandler(AuthorizationResponseHandlers.error())
                        // adds pattern matching on top of the exact redirect_uri matching spring does,
                        // for public clients whose redirect uri cannot be registered up front. note that
                        // this replaces the whole validator composition spring built in its own init, so
                        // authorizationEndpointValidator() has to carry those rules along
                        .authenticationProviders(providers -> providers.forEach(provider -> {
                            if (provider instanceof OAuth2AuthorizationCodeRequestAuthenticationProvider codeRequestProvider) {
                                codeRequestProvider.setAuthenticationValidator(
                                        RedirectUriPatternValidator.authorizationEndpointValidator());
                            }
                        })))
                // lets a public client that opted in via forceRefreshToken receive a refresh token. the
                // provider holds its generator final without a setter, so it is rebuilt around a generator
                // that wraps - not replaces - the default one, see PublicClientRefreshTokenGenerator.
                // both shared objects are already populated at this point: OAuth2TokenEndpointConfigurer
                // builds the default providers before it hands them to this consumer
                // spring authenticates a public client only on a pkce token request, so a public client
                // refreshing its token arrives unauthenticated. added converters and providers are put in
                // front of the default ones, which is what these two need: the default
                // PublicClientAuthenticationProvider would reject the request over the missing
                // code_verifier before ours ever sees it
                .clientAuthentication(c -> c
                        .authenticationConverter(new PublicClientRefreshTokenAuthenticationConverter())
                        .authenticationProvider(new PublicClientRefreshTokenAuthenticationProvider(registeredClientRepository))
                        // private_key_jwt (the connectors of EDUC-5) is handled by spring's own
                        // JwtClientAssertionAuthenticationProvider, which is part of the defaults. what it does
                        // not do is refuse a second use of the same assertion
                        .authenticationProviders(providers -> providers.forEach(provider -> {
                            if (provider instanceof JwtClientAssertionAuthenticationProvider assertionProvider) {
                                assertionProvider.setJwtDecoderFactory(clientAssertionDecoderFactory(replayStore,
                                        clientIdMetadataDocumentStore == null ? null : clientIdMetadataDocumentStore::keysForUnknownKid));
                            }
                        }))
                        // last, it replaces the invalid_client of the ones in front for a refresh by a listed client that cannot be
                        // resolved (F-005 AC-52); see ClientIdMetadataUnresolvableRefreshAuthenticationProvider
                        .authenticationProviders(providers -> providers.add(
                                new ClientIdMetadataUnresolvableRefreshAuthenticationProvider(registeredClientRepository))))
                .tokenEndpoint(t -> t.authenticationProviders(providers -> tokenEndpointProviders(providers,
                        http.getSharedObject(OAuth2TokenGenerator.class), http.getSharedObject(OAuth2AuthorizationService.class),
                        dPoPProofValidator, launchTokenVerifier, ResourceTokenExchangeAuthenticationProvider.repositoryToolPermissions(),
                        () -> ResourceBinding.restAudience(ApplicationInfoList.getHomeRepository()),
                        () -> oAuth2ConfigService.getDefaultConfig().getPublicClientRefreshTokenMaxAge(),
                        Clock.systemUTC())))
                // RFC 9207 and the Client ID Metadata Documents in the metadata (F-005 AC-37, AC-56)
                .authorizationServerMetadataEndpoint(m -> m.authorizationServerMetadataCustomizer(new AuthorizationServerMetadataCustomizer(() -> {
                    ClientIdMetadataRegisteredClientRepository source = registeredClientRepository.clientIdMetadataClients();
                    return source != null && source.isEnabled();
                }, registeredClientRepository::hasStaticPublicClient)));
        return http.build();
    }


    /**
     * Puts the providers of this repository into the list of the token endpoint, which Spring has filled with its defaults:
     * <ul>
     *   <li>the refresh of a delegated access in front of the default refresh;</li>
     *   <li>the code exchange rebuilt around a generator that can hand a refresh token to a public client, see
     *       {@link PublicClientRefreshTokenGenerator};</li>
     *   <li>one chain for the token exchange (F-002, {@link TokenExchangeProviderChain}) instead of Spring's standard exchange: the launch
     *       token exchange of a connector and the exchange of a resource-bound access token for the REST API; everything else is refused
     *       with {@code invalid_request};</li>
     *   <li>the {@code resource} check (F-001) inside every provider that issues tokens for the code exchange or the refresh, after all of
     *       them are in the list. A check in a provider of its own would be swallowed by the ProviderManager;</li>
     *   <li>around the refresh, the lifetime and the reuse detection of the refresh tokens of public clients (F-008 AC-12 to AC-19), and
     *       around the code and device code exchange the hand-over of the client authentication method, see {@link RefreshTokenGuard}.</li>
     * </ul>
     */
    static void tokenEndpointProviders(List<AuthenticationProvider> providers, OAuth2TokenGenerator<? extends OAuth2Token> defaultTokenGenerator,
                                       OAuth2AuthorizationService authorizationService, DPoPProofValidator dPoPProofValidator,
                                       LaunchTokenVerifier launchTokenVerifier,
                                       ResourceTokenExchangeAuthenticationProvider.ToolPermissionChecker toolPermissions,
                                       Supplier<String> restAudience) {
        tokenEndpointProviders(providers, defaultTokenGenerator, authorizationService, dPoPProofValidator, launchTokenVerifier, toolPermissions,
                restAudience, () -> Duration.ofDays(30), Clock.systemUTC());
    }

    /**
     * @param refreshTokenMaxAge the longest life of a refresh token of a public client, counted from the authorization (F-008 AC-15)
     */
    public static void tokenEndpointProviders(List<AuthenticationProvider> providers, OAuth2TokenGenerator<? extends OAuth2Token> defaultTokenGenerator,
                                       OAuth2AuthorizationService authorizationService, DPoPProofValidator dPoPProofValidator,
                                       LaunchTokenVerifier launchTokenVerifier,
                                       ResourceTokenExchangeAuthenticationProvider.ToolPermissionChecker toolPermissions,
                                       Supplier<String> restAudience, Supplier<Duration> refreshTokenMaxAge, Clock clock) {
        OAuth2TokenGenerator<OAuth2Token> tokenGenerator = new PublicClientRefreshTokenGenerator(defaultTokenGenerator);
        providers.replaceAll(provider ->
                (provider instanceof OAuth2AuthorizationCodeAuthenticationProvider)
                        ? new OAuth2AuthorizationCodeAuthenticationProvider(authorizationService, tokenGenerator)
                        : provider);
        providers.removeIf(provider -> provider instanceof OAuth2TokenExchangeAuthenticationProvider);
        // in front of the default providers: they take what is theirs (a launch token exchange, the refresh of a delegated access) and return
        // null for everything else
        providers.add(0, new DelegatedRefreshTokenAuthenticationProvider(authorizationService, defaultTokenGenerator, dPoPProofValidator));
        providers.add(0, new TokenExchangeProviderChain(List.of(
                new ConnectorLaunchTokenExchangeAuthenticationProvider(authorizationService, defaultTokenGenerator, launchTokenVerifier,
                        dPoPProofValidator),
                new ResourceTokenExchangeAuthenticationProvider(authorizationService, defaultTokenGenerator, dPoPProofValidator,
                        toolPermissions, restAudience))));
        ResourceTokenRequestValidator.wrapAll(providers, authorizationService);
        // outermost: the reuse of a rotated refresh token and the end of its life come before everything else (F-008 AC-12 to AC-19)
        new RefreshTokenGuard(authorizationService, refreshTokenMaxAge, clock).wrapAll(providers);
    }

    /**
     * the decoder of spring for the assertion of a private_key_jwt client, with its validation extended by a
     * single use of the {@code jti} (rfc 7523 leaves it open, but an assertion that can be replayed for as long
     * as it is valid is no proof of anything)
     */
    public static JwtDecoderFactory<RegisteredClient> clientAssertionDecoderFactory(ReplayStore replayStore) {
        return clientAssertionDecoderFactory(replayStore, null);
    }

    /**
     * @param keyRefresher the keys of a client of a client metadata document for an assertion with an unknown {@code kid} (F-008 AC-37); null
     *                     if there is none
     */
    public static JwtDecoderFactory<RegisteredClient> clientAssertionDecoderFactory(ReplayStore replayStore,
                                                                                    Function<String, java.util.Optional<com.nimbusds.jose.jwk.JWKSet>> keyRefresher) {
        Function<RegisteredClient, OAuth2TokenValidator<Jwt>> validators = client -> new DelegatingOAuth2TokenValidator<>(
                JwtClientAssertionDecoderFactory.DEFAULT_JWT_VALIDATOR_FACTORY.apply(client),
                singleUseValidator(replayStore, client.getClientId()));
        JwtClientAssertionDecoderFactory factory = new JwtClientAssertionDecoderFactory();
        factory.setJwtValidatorFactory(validators);
        // F-005 AC-44: a client of a client metadata document is verified against the keys of its document, which the safe fetcher got;
        // Spring's factory would fetch a key set url itself. The clients of the configuration stay with Spring's factory
        ClientIdMetadataClientAssertionDecoderFactory documentClients = keyRefresher == null
                ? new ClientIdMetadataClientAssertionDecoderFactory(validators)
                : new ClientIdMetadataClientAssertionDecoderFactory(validators, keyRefresher);
        return client -> ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(client)
                ? documentClients.createDecoder(client) : factory.createDecoder(client);
    }

    static OAuth2TokenValidator<Jwt> singleUseValidator(ReplayStore replayStore, String clientId) {
        return jwt -> {
            if (StringUtils.isBlank(jwt.getId()) || jwt.getExpiresAt() == null) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT, "the assertion needs a jti and an exp", null));
            }
            Duration ttl = Duration.between(Instant.now(), jwt.getExpiresAt()).plusSeconds(60);
            if (replayStore.markUsed("client-assertion", clientId + ":" + jwt.getId(), ttl.isNegative() || ttl.isZero() ? Duration.ofSeconds(1) : ttl)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT, "the assertion was already used", null));
        };
    }

    /**
     * the endpoints a user agent is sent to and where a redirect to the login page is the right answer,
     * as opposed to the endpoints a client calls directly
     */
    private static RequestMatcher browserFacingEndpoints() {
        return new OrRequestMatcher(
                PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/authorize"),
                PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/device_verification"),
                PathPatternRequestMatcher.withDefaults().matcher("/rest/authentication/v1/oauth2consent"),
                PathPatternRequestMatcher.withDefaults().matcher("/components/oauth2consent"));
    }

    /**
     * The entry point of the authorization server chain: the login page for the endpoints a browser is sent to, the oauth2 error
     * {@code invalid_client} (F-002 AC-21) for the endpoints a client has to authenticate at, an empty 401 for everything else.
     */
    static AuthenticationEntryPoint entryPoint(AuthenticationEntryPoint loginEntryPoint) {
        return new DelegatingAuthenticationEntryPoint(
                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                List.of(new RequestMatcherEntry<AuthenticationEntryPoint>(browserFacingEndpoints(), loginEntryPoint),
                        new RequestMatcherEntry<AuthenticationEntryPoint>(clientAuthenticatedEndpoints(), new ClientAuthenticationEntryPoint())));
    }

    /**
     * the endpoints a client has to authenticate at: token, introspection and revocation
     */
    private static RequestMatcher clientAuthenticatedEndpoints() {
        return new OrRequestMatcher(
                PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/token"),
                PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/introspect"),
                PathPatternRequestMatcher.withDefaults().matcher("/oauth2server/revoke"));
    }

    String getLoginPath(){
        if(Arrays.asList(env.getActiveProfiles()).contains(SecurityConfigurationSaml.PROFILE_ID)){
            return SecurityConfigurationSaml.getLoginPath();
        }
        if(Arrays.asList(env.getActiveProfiles()).contains(SecurityConfigurationOAuth2.PROFILE_ID)){
            return "/shibboleth";
        }
        return "/components/login?next=/shibboleth";
    }


    @Bean
    LoginUrlAuthenticationEntryPoint loginUrlAuthenticationEntryPoint(){
        return new LoginUrlAuthenticationEntryPoint(getLoginPath());
    }


    /** The clients of the configuration that are valid. */
    private List<RegisteredClient> staticClientList() {
        List<RegisteredClient> clients = new ArrayList<>();
        try {
            String restAudience = ResourceBinding.restAudience(ApplicationInfoList.getHomeRepository());
            for (OAuth2Config.Client client : RegisteredClientMapper.dropClientsNamingOtherClients(oAuth2ConfigService.getDefaultConfig().getClients())) {
                try {
                    clients.add(RegisteredClientMapper.toRegisteredClient(client, restAudience));
                } catch (Throwable e) {
                    // one bad entry used to take every other client down with it, because the whole
                    // mapping ran inside a single try block
                    log.error("oauth2 client {} is misconfigured and will not be available: {}",
                            client.getClientId(), e.getMessage(), e);
                }
            }
        } catch (Throwable e) {
            log.error("could not read the oauth2 client configuration, no client will be available", e);
        }
        warnAboutUnknownExchangeResources(clients);
        return clients;
    }

    private static RegisteredClientRepository staticRegisteredClients(List<RegisteredClient> clients) {
        if (clients.isEmpty()) {
            log.error("no usable oauth2 client is configured, every authorization request will be rejected");
            return EMPTY_REGISTERED_CLIENT_REPOSITORY;
        }
        return new InMemoryRegisteredClientRepository(clients);
    }

    /**
     * An {@code exchangeFrom} entry that is the {@code resources} entry of no client can never match a token: the operator probably mistyped it
     * (F-002). The client is registered all the same.
     *
     * @return the warnings that were logged
     */
    static List<String> warnAboutUnknownExchangeResources(List<RegisteredClient> clients) {
        Set<String> known = new java.util.HashSet<>();
        clients.forEach(client -> known.addAll(ResourceBinding.resources(client)));
        List<String> warnings = new ArrayList<>();
        for (RegisteredClient client : clients) {
            for (String entry : ResourceBinding.exchangeFrom(client)) {
                if (!known.contains(entry)) {
                    String warning = "oauth2 client " + client.getClientId() + " may exchange tokens of " + entry + ", which is no resource of any client";
                    log.warn(warning);
                    warnings.add(warning);
                }
            }
        }
        return warnings;
    }

    /**
     * The clients of the configuration first, then the clients of the Client ID Metadata Documents (F-005) if the store is there. Rebuilt on a
     * refresh of the configuration, like the static clients it wraps; so is the allow-list, while fetcher and store stay (F-005 AC-42).
     */
    @RefreshScope
    @Bean
    public ClientSources registeredClientRepository() {
        oAuth2ConfigService.warnAboutIgnoredKeys();
        List<RegisteredClientRepository> further = new ArrayList<>();
        if (clientIdMetadataDocumentStore != null) {
            further.add(new ClientIdMetadataRegisteredClientRepository(clientIdMetadataConfig(), clientIdMetadataDocumentStore));
        }
        List<RegisteredClient> staticClients = staticClientList();
        // F-008 AC-38: a static public client makes the server announce none as token endpoint authentication method
        boolean staticPublicClient = staticClients.stream()
                .anyMatch(client -> client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE));
        return new CompositeRegisteredClientRepository(staticRegisteredClients(staticClients), further, staticPublicClient);
    }

    /** The allow-list of the configuration; an empty one, which switches the feature off, if it cannot be read. */
    private ClientIdMetadataConfig clientIdMetadataConfig() {
        try {
            ApplicationInfo home = ApplicationInfoList.getHomeRepository();
            return oAuth2ConfigService.getClientIdMetadataConfig(home == null ? null : home.getClientBaseUrl(), ResourceBinding.restAudience(home));
        } catch (Throwable e) {
            log.error("could not read the allowed client id metadata documents, none will be available", e);
            return ClientIdMetadataConfig.empty();
        }
    }

    /**
     * Stands in for the client repository when not a single client could be built.
     * <p>
     * Neither of the obvious alternatives works: {@code InMemoryRegisteredClientRepository} rejects an
     * empty list, which would fail the whole application context, and returning {@code null} makes spring
     * register a {@code NullBean} - the {@link RefreshScope} proxy then fails every single request with
     * {@code IllegalArgumentException: object is not an instance of declaring class}, which says nothing
     * about the actual configuration problem. Finding no client instead produces a plain
     * {@code invalid_client} response.
     */
    private static final RegisteredClientRepository EMPTY_REGISTERED_CLIENT_REPOSITORY = new RegisteredClientRepository() {
        @Override
        public void save(RegisteredClient registeredClient) {
            throw new UnsupportedOperationException("the oauth2 clients of this repository are read from the configuration");
        }

        @Override
        public RegisteredClient findById(String id) {
            return null;
        }

        @Override
        public RegisteredClient findByClientId(String clientId) {
            return null;
        }
    };

    @Bean
    public JWKSource<SecurityContext> jwkSource() throws Exception {
        return oAuth2ConfigService.getJwkSource();
    }

    @Bean
    public AuthorizationServerSettings authorizationServerSettings() {
        log.info("AuthorizationServerSettings server oauth2 config");
        return AuthorizationServerSettings.builder()
                //prevent oauth2server is using the same base path as oidc client (/oauth2)
                .authorizationEndpoint("/oauth2server/authorize")
                .tokenEndpoint("/oauth2server/token")
                .jwkSetEndpoint("/oauth2server/jwks")
                .oidcUserInfoEndpoint("/oauth2server/userinfo")
                .oidcClientRegistrationEndpoint("/oauth2server/register")
                .deviceAuthorizationEndpoint("/oauth2server/device_authorization_endpoint")
                .deviceVerificationEndpoint("/oauth2server/device_verification")
                .tokenRevocationEndpoint("/oauth2server/revoke")
                .tokenIntrospectionEndpoint("/oauth2server/introspect")
                .build();
    }

    /**
     * prevent shibboleth path will be cached in SPRING_SECURITY_SAVED_REQUEST
     * when oauth2server is unauthenticated and redirects to shibboleth servlet
     * this would prevent redirect back to /oauth2server/authorize after successfull auth
     * @return
     */
    @Bean
    public RequestCache requestCache() {
        HttpSessionRequestCache requestCache = new HttpSessionRequestCache();
        requestCache.setRequestMatcher(
                new NegatedRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher("/shibboleth/**"))
        );
        return requestCache;
    }
}
