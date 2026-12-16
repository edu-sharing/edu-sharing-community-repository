package org.edu_sharing.spring.security.server.oauth2.delegated;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The token exchange (RFC 8693) of a launch token for a delegated access token (EDUC-5): the connector presents the launch token it received from
 * this repository and gets an access token for the one node of the launch, bound to its DPoP key, and a refresh token.
 * <p>
 * Registered at the token endpoint in front of the default provider of Spring. It handles <em>only</em> an exchange whose subject token is a JWT
 * with the {@code typ} of a launch token; for anything else it returns null, so the default provider (and later other token types) is not affected.
 * <p>
 * The request must be authenticated as a client by {@code private_key_jwt}, the client must be allowed the token exchange grant, it must not send an
 * {@code actor_token}, and a DPoP proof is mandatory (it fixes the key the tokens are bound to). The launch token is verified by {@link
 * LaunchTokenVerifier}. The access token is made by the token generator of the authorization server: the {@code cnf.jkt} claim comes from the
 * proof (default customizer of Spring), {@code node} and {@code actions} from {@link DelegatedAccessTokenCustomizer}.
 */
@Slf4j
public final class ConnectorLaunchTokenExchangeAuthenticationProvider implements AuthenticationProvider {

    private static final String JWT_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:jwt";
    private static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

    private final OAuth2AuthorizationService authorizationService;
    private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;
    private final LaunchTokenVerifier launchTokenVerifier;
    private final DPoPProofValidator proofValidator;

    public ConnectorLaunchTokenExchangeAuthenticationProvider(OAuth2AuthorizationService authorizationService,
                                                              OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
                                                              LaunchTokenVerifier launchTokenVerifier, DPoPProofValidator proofValidator) {
        this.authorizationService = authorizationService;
        this.tokenGenerator = tokenGenerator;
        this.launchTokenVerifier = launchTokenVerifier;
        this.proofValidator = proofValidator;
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2TokenExchangeAuthenticationToken.class.isAssignableFrom(authentication);
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2TokenExchangeAuthenticationToken exchange = (OAuth2TokenExchangeAuthenticationToken) authentication;
        if (!JWT_TOKEN_TYPE.equals(exchange.getSubjectTokenType()) || !LaunchTokenVerifier.isLaunchToken(exchange.getSubjectToken())) {
            // not ours: the default provider handles it
            return null;
        }

        OAuth2ClientAuthenticationToken clientPrincipal = DelegatedAuthorization.authenticatedClient(exchange);
        RegisteredClient client = clientPrincipal.getRegisteredClient();
        if (!ResourceBinding.exchangeFrom(client).isEmpty()) {
            // a client that exchanges access tokens of resources (F-002) is no connector, even if it holds a launch token
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        if (!ClientAuthenticationMethod.PRIVATE_KEY_JWT.equals(clientPrincipal.getClientAuthenticationMethod())) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                    "a launch token is exchanged by a client that authenticates with private_key_jwt", null));
        }
        if (!client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.TOKEN_EXCHANGE)) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        if (StringUtils.isNotBlank(exchange.getActorToken())) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
                    "actor_token is not supported for a launch token", null));
        }
        Set<String> scopes = new LinkedHashSet<>();
        if (exchange.getScopes() != null) {
            for (String scope : exchange.getScopes()) {
                if (!client.getScopes().contains(scope)) {
                    throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_SCOPE);
                }
                scopes.add(scope);
            }
        }

        // the proof first: a request without a valid one must not use up the launch token
        DPoPProofValidator.Result proof = verifyProof(exchange);
        LaunchTokenVerifier.Launch launch;
        try {
            launch = launchTokenVerifier.verify(exchange.getSubjectToken(), client.getClientId());
        } catch (LaunchTokenException e) {
            log.warn("launch token of client {} rejected: {}", client.getClientId(), e.getMessage());
            throw DelegatedAuthorization.invalidGrant(e.getMessage());
        }

        Instant now = Instant.now();
        Authentication principal = UsernamePasswordAuthenticationToken.authenticated(launch.subject(), null, List.of());
        OAuth2Authorization.Builder authorization = OAuth2Authorization.withRegisteredClient(client)
                .principalName(launch.subject())
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .authorizedScopes(scopes)
                .attribute(Principal.class.getName(), principal)
                .attribute(DelegatedAuthorization.ATTRIBUTE_NODE, launch.node())
                .attribute(DelegatedAuthorization.ATTRIBUTE_ACTIONS, new ArrayList<>(launch.actions()))
                .attribute(DelegatedAuthorization.ATTRIBUTE_JKT, proof.jkt())
                .attribute(DelegatedAuthorization.ATTRIBUTE_FIRST_ISSUED_AT, Long.toString(now.getEpochSecond()));

        DefaultOAuth2TokenContext.Builder context = DefaultOAuth2TokenContext.builder()
                .registeredClient(client)
                .principal(principal)
                .authorizationServerContext(AuthorizationServerContextHolder.getContext())
                .authorizedScopes(scopes)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .authorizationGrant(exchange)
                .put(OAuth2TokenContext.DPOP_PROOF_KEY, proof.proof());

        // the customizer reads node and actions from the authorization of the context
        OAuth2TokenContext accessTokenContext = context.tokenType(OAuth2TokenType.ACCESS_TOKEN).authorization(authorization.build()).build();
        OAuth2Token generatedAccessToken = tokenGenerator.generate(accessTokenContext);
        if (generatedAccessToken == null) {
            throw DelegatedAuthorization.serverError("the token generator failed to generate the access token");
        }
        OAuth2AccessToken accessToken = DelegatedAuthorization.addAccessToken(authorization, generatedAccessToken, accessTokenContext);

        OAuth2RefreshToken refreshToken = null;
        if (client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
            OAuth2TokenContext refreshTokenContext = context.tokenType(OAuth2TokenType.REFRESH_TOKEN).authorization(authorization.build()).build();
            if (!(tokenGenerator.generate(refreshTokenContext) instanceof OAuth2RefreshToken generated)) {
                throw DelegatedAuthorization.serverError("the token generator failed to generate the refresh token");
            }
            refreshToken = DelegatedAuthorization.clampRefreshToken(generated, now.plus(DelegatedAuthorization.MAX_REFRESH_LIFETIME));
            authorization.refreshToken(refreshToken);
        }
        authorizationService.save(authorization.build());

        Map<String, Object> additionalParameters = new HashMap<>();
        additionalParameters.put(OAuth2ParameterNames.ISSUED_TOKEN_TYPE,
                StringUtils.defaultIfBlank(exchange.getRequestedTokenType(), ACCESS_TOKEN_TYPE));
        return new OAuth2AccessTokenAuthenticationToken(client, clientPrincipal, accessToken, refreshToken, additionalParameters);
    }

    private DPoPProofValidator.Result verifyProof(OAuth2TokenExchangeAuthenticationToken exchange) {
        Map<String, Object> parameters = exchange.getAdditionalParameters();
        String proof = (String) parameters.get("dpop_proof");
        if (StringUtils.isBlank(proof)) {
            throw DelegatedAuthorization.invalidDPoPProof("a DPoP proof is required");
        }
        String path = DelegatedAuthorization.targetPath(parameters.get("dpop_target_uri"));
        if (path == null) {
            throw DelegatedAuthorization.invalidDPoPProof("the target of the request is unknown");
        }
        try {
            return proofValidator.validate(proof, (String) parameters.get("dpop_method"), path, null, false, null);
        } catch (DPoPProofException e) {
            log.warn("DPoP proof at the token endpoint rejected: {}", e.getMessage());
            throw DelegatedAuthorization.invalidDPoPProof(e.getMessage());
        }
    }
}
