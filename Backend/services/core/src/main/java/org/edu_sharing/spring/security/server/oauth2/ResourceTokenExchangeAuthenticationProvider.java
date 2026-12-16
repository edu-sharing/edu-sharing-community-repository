package org.edu_sharing.spring.security.server.oauth2;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.toolpermission.ToolPermissionServiceFactory;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofException;
import org.edu_sharing.spring.security.server.oauth2.delegated.DPoPProofValidator;
import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAuthorization;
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
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.security.Principal;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The exchange (RFC 8693) of an access token that is bound to a resource (F-001) for a short-lived access token of the REST API, on behalf of
 * the same user (F-002). The resource server that received the token must not forward it to the REST API; it exchanges it here.
 * <p>
 * Only a confidential client with {@code exchangeFrom} may exchange, and only a token of this repository that is still active, issued for exactly
 * one of the resources of {@code exchangeFrom}, of a user with the tool permission {@code TOOLPERMISSION_MCP}. Spring's standard exchange checks
 * neither. The issued token has the REST audience only, {@code azp} and {@code act} ({@link ResourceAudienceTokenCustomizer}), lives five minutes
 * and has no refresh token; the scopes are the intersection of the request, the subject token's authorization and the client, without
 * {@code mcp:write} if the user lacks {@code TOOLPERMISSION_MCP_WRITE}.
 * <p>
 * All checks run here, inside the provider that issues the token: the {@code ProviderManager} would go on with the next provider after an
 * exception. The provider returns null for an exchange of another subject token type, see {@link TokenExchangeProviderChain}.
 */
@Slf4j
public final class ResourceTokenExchangeAuthenticationProvider implements AuthenticationProvider {

    /** Attribute of the saved authorization: the id of the authorization of the subject token (stored in the column {@code parent_id}). */
    public static final String ATTRIBUTE_ORIGIN = "edu-sharing.exchange.origin";
    /** Attribute of the saved authorization: the audience of the issued token, the REST audience. */
    public static final String ATTRIBUTE_AUDIENCE = "edu-sharing.exchange.audience";

    /** Lifetime of the issued access token. */
    public static final Duration ACCESS_TOKEN_TIME_TO_LIVE = Duration.ofMinutes(5);
    /** The scope that is kept only for a user with {@code TOOLPERMISSION_MCP_WRITE}. */
    public static final String SCOPE_WRITE = "mcp:write";

    private static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

    /** Evaluates a tool permission for a user, independent of the user the token endpoint runs as. */
    @FunctionalInterface
    public interface ToolPermissionChecker {
        boolean hasToolPermission(String userName, String toolPermission);
    }

    private final OAuth2AuthorizationService authorizationService;
    private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;
    private final DPoPProofValidator proofValidator;
    private final ToolPermissionChecker toolPermissions;
    private final Supplier<String> restAudience;

    public ResourceTokenExchangeAuthenticationProvider(OAuth2AuthorizationService authorizationService,
                                                       OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
                                                       DPoPProofValidator proofValidator, ToolPermissionChecker toolPermissions,
                                                       Supplier<String> restAudience) {
        this.authorizationService = authorizationService;
        this.tokenGenerator = tokenGenerator;
        this.proofValidator = proofValidator;
        this.toolPermissions = toolPermissions;
        this.restAudience = restAudience;
    }

    /** The tool permissions of the repository, evaluated as the given user ({@code runAs}, as for the users of the other logins). */
    public static ToolPermissionChecker repositoryToolPermissions() {
        return (userName, toolPermission) -> AuthenticationUtil.runAs(
                () -> ToolPermissionServiceFactory.getInstance().hasToolPermission(toolPermission, true), userName);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2TokenExchangeAuthenticationToken.class.isAssignableFrom(authentication);
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2TokenExchangeAuthenticationToken exchange = (OAuth2TokenExchangeAuthenticationToken) authentication;
        if (!ACCESS_TOKEN_TYPE.equals(exchange.getSubjectTokenType())) {
            // not ours: a launch token of a connector, or something nobody handles
            return null;
        }

        if (!(exchange.getPrincipal() instanceof OAuth2ClientAuthenticationToken clientPrincipal) || !clientPrincipal.isAuthenticated()
                || !isConfidential(clientPrincipal.getClientAuthenticationMethod())) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                    "a token is exchanged by a confidential client", null));
        }
        RegisteredClient client = clientPrincipal.getRegisteredClient();
        List<String> exchangeFrom = ResourceBinding.exchangeFrom(client);
        if (exchangeFrom.isEmpty() || !client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.TOKEN_EXCHANGE)) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        if (StringUtils.isNotBlank(exchange.getActorToken())) {
            throw invalidRequest("actor_token is not supported");
        }
        if (StringUtils.isNotBlank(exchange.getRequestedTokenType()) && !ACCESS_TOKEN_TYPE.equals(exchange.getRequestedTokenType())) {
            throw invalidRequest("only an access token can be requested");
        }
        String audience = restAudience.get();
        checkTarget(exchange, audience);
        if (audience == null) {
            throw DelegatedAuthorization.serverError("the base url of the repository is not known");
        }

        OAuth2Authorization subject = authorizationService.findByToken(exchange.getSubjectToken(), OAuth2TokenType.ACCESS_TOKEN);
        OAuth2Authorization.Token<OAuth2AccessToken> subjectToken = subject == null ? null : subject.getAccessToken();
        if (subjectToken == null || !subjectToken.isActive()) {
            throw DelegatedAuthorization.invalidGrant("the subject token is unknown, expired or revoked");
        }
        Object aud = subjectToken.getClaims() == null ? null : subjectToken.getClaims().get("aud");
        Collection<?> audiences = aud instanceof Collection<?> collection ? collection : aud == null ? List.of() : List.of(aud);
        if (audiences.size() != 1 || !exchangeFrom.contains(String.valueOf(audiences.iterator().next()))) {
            throw DelegatedAuthorization.invalidGrant("the subject token was not issued for a resource of the client");
        }

        String user = subject.getPrincipalName();
        if (!toolPermissions.hasToolPermission(user, CCConstants.CCM_VALUE_TOOLPERMISSION_MCP)) {
            log.info("token exchange of client {} refused: the user has no tool permission {}", client.getClientId(),
                    CCConstants.CCM_VALUE_TOOLPERMISSION_MCP);
            throw DelegatedAuthorization.invalidGrant("the user may not use the token exchange");
        }
        Set<String> scopes = scopes(exchange, subject, client, user);

        DPoPProofValidator.Result proof = exchange.getAdditionalParameters().get("dpop_proof") == null ? null : verifyProof(exchange);

        Authentication principal = UsernamePasswordAuthenticationToken.authenticated(user, null, List.of());
        OAuth2Authorization.Builder authorization = OAuth2Authorization.withRegisteredClient(client)
                .principalName(user)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .authorizedScopes(scopes)
                .attribute(Principal.class.getName(), principal)
                .attribute(ATTRIBUTE_ORIGIN, subject.getId())
                .attribute(ATTRIBUTE_AUDIENCE, audience);

        // the lifetime and the format are fixed here, whatever the client is configured with
        RegisteredClient issuing = RegisteredClient.from(client)
                .tokenSettings(TokenSettings.withSettings(client.getTokenSettings().getSettings())
                        .accessTokenTimeToLive(ACCESS_TOKEN_TIME_TO_LIVE)
                        .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                        .build())
                .build();
        DefaultOAuth2TokenContext.Builder context = DefaultOAuth2TokenContext.builder()
                .registeredClient(issuing)
                .principal(principal)
                .authorizationServerContext(AuthorizationServerContextHolder.getContext())
                .authorizedScopes(scopes)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .authorizationGrant(exchange);
        if (proof != null) {
            context.put(OAuth2TokenContext.DPOP_PROOF_KEY, proof.proof());
        }
        // the customizer reads the audience from the authorization of the context
        OAuth2TokenContext accessTokenContext = context.tokenType(OAuth2TokenType.ACCESS_TOKEN).authorization(authorization.build()).build();
        OAuth2Token generated = tokenGenerator.generate(accessTokenContext);
        if (generated == null) {
            throw DelegatedAuthorization.serverError("the token generator failed to generate the access token");
        }
        OAuth2AccessToken accessToken = DelegatedAuthorization.addAccessToken(authorization, generated, accessTokenContext, false);
        authorizationService.save(authorization.build());

        Map<String, Object> additionalParameters = new HashMap<>();
        additionalParameters.put(OAuth2ParameterNames.ISSUED_TOKEN_TYPE, ACCESS_TOKEN_TYPE);
        return new OAuth2AccessTokenAuthenticationToken(client, clientPrincipal, accessToken, null, additionalParameters);
    }

    private static boolean isConfidential(ClientAuthenticationMethod method) {
        return ClientAuthenticationMethod.PRIVATE_KEY_JWT.equals(method) || ClientAuthenticationMethod.CLIENT_SECRET_BASIC.equals(method);
    }

    /** {@code resource} and {@code audience} may only name the REST audience, once. */
    private static void checkTarget(OAuth2TokenExchangeAuthenticationToken exchange, String audience) {
        Set<String> targets = new LinkedHashSet<>();
        if (exchange.getResources() != null) {
            targets.addAll(exchange.getResources());
        }
        if (exchange.getAudiences() != null) {
            targets.addAll(exchange.getAudiences());
        }
        if (!targets.isEmpty() && (targets.size() != 1 || !targets.contains(audience))) {
            throw new OAuth2AuthenticationException(new OAuth2Error(ResourceBinding.INVALID_TARGET,
                    "the target of the exchange is the REST API only", ResourceBinding.INVALID_TARGET_URI));
        }
    }

    /**
     * The scopes of the issued token: requested (all if none) within the scopes of the subject token's authorization and of the client, and
     * {@code mcp:write} only for a user with {@code TOOLPERMISSION_MCP_WRITE}.
     */
    private Set<String> scopes(OAuth2TokenExchangeAuthenticationToken exchange, OAuth2Authorization subject, RegisteredClient client,
                               String user) {
        Set<String> scopes = new LinkedHashSet<>(exchange.getScopes() == null || exchange.getScopes().isEmpty()
                ? subject.getAuthorizedScopes() : exchange.getScopes());
        scopes.retainAll(subject.getAuthorizedScopes());
        scopes.retainAll(client.getScopes());
        if (scopes.contains(SCOPE_WRITE) && !toolPermissions.hasToolPermission(user, CCConstants.CCM_VALUE_TOOLPERMISSION_MCP_WRITE)) {
            scopes.remove(SCOPE_WRITE);
        }
        if (scopes.isEmpty()) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_SCOPE,
                    "no scope is left that the request, the subject token and the client share", null));
        }
        return scopes;
    }

    private DPoPProofValidator.Result verifyProof(OAuth2TokenExchangeAuthenticationToken exchange) {
        Map<String, Object> parameters = exchange.getAdditionalParameters();
        String path = DelegatedAuthorization.targetPath(parameters.get("dpop_target_uri"));
        if (path == null) {
            throw DelegatedAuthorization.invalidDPoPProof("the target of the request is unknown");
        }
        try {
            return proofValidator.validate((String) parameters.get("dpop_proof"), (String) parameters.get("dpop_method"), path, null, false, null);
        } catch (DPoPProofException e) {
            log.warn("DPoP proof at the token endpoint rejected: {}", e.getMessage());
            throw DelegatedAuthorization.invalidDPoPProof(e.getMessage());
        }
    }

    private static OAuth2AuthenticationException invalidRequest(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST, description, null));
    }
}
