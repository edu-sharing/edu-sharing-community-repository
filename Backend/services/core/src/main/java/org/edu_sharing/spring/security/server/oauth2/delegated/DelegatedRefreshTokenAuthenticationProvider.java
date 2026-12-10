package org.edu_sharing.spring.security.server.oauth2.delegated;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.security.Principal;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * The refresh of a delegated access token (EDUC-5). Spring binds a refresh token to the DPoP key only for public clients, and does not limit how
 * long a token can be refreshed, so a refresh of a delegated authorization (see {@link DelegatedAuthorization#isDelegated}) is done here:
 * <ul>
 *   <li>a DPoP proof is mandatory and its key must have the thumbprint the tokens were bound to ({@code jkt});</li>
 *   <li>the refresh stops {@link DelegatedAuthorization#MAX_REFRESH_LIFETIME} after the first issuance: the expiry of the refresh token is the
 *       smaller of the configured one and that deadline, and a refresh after it is refused;</li>
 *   <li>the refresh token is rotated with every use; the new access token keeps {@code node}, {@code actions} and the binding to the key.</li>
 * </ul>
 * Any other refresh is left to the default provider of Spring (this returns null for it).
 */
@Slf4j
public final class DelegatedRefreshTokenAuthenticationProvider implements AuthenticationProvider {

    private final OAuth2AuthorizationService authorizationService;
    private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;
    private final DPoPProofValidator proofValidator;

    public DelegatedRefreshTokenAuthenticationProvider(OAuth2AuthorizationService authorizationService,
                                                       OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
                                                       DPoPProofValidator proofValidator) {
        this.authorizationService = authorizationService;
        this.tokenGenerator = tokenGenerator;
        this.proofValidator = proofValidator;
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2RefreshTokenAuthenticationToken.class.isAssignableFrom(authentication);
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2RefreshTokenAuthenticationToken refresh = (OAuth2RefreshTokenAuthenticationToken) authentication;
        OAuth2Authorization authorization = authorizationService.findByToken(refresh.getRefreshToken(), OAuth2TokenType.REFRESH_TOKEN);
        if (!DelegatedAuthorization.isDelegated(authorization)) {
            return null;
        }

        OAuth2ClientAuthenticationToken clientPrincipal = DelegatedAuthorization.authenticatedClient(refresh);
        RegisteredClient client = clientPrincipal.getRegisteredClient();
        if (!client.getId().equals(authorization.getRegisteredClientId())) {
            throw DelegatedAuthorization.invalidGrant("the refresh token was issued to another client");
        }
        if (!client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT);
        }
        OAuth2Authorization.Token<OAuth2RefreshToken> current = authorization.getRefreshToken();
        if (current == null || !current.isActive()) {
            throw DelegatedAuthorization.invalidGrant("the refresh token is not active");
        }
        Instant deadline = DelegatedAuthorization.refreshDeadline(authorization);
        if (!Instant.now().isBefore(deadline)) {
            log.info("refresh of a delegated access refused: the maximum lifetime is over");
            throw DelegatedAuthorization.invalidGrant("the refresh token reached its maximum lifetime");
        }
        Set<String> authorizedScopes = authorization.getAuthorizedScopes();
        Set<String> scopes = refresh.getScopes() == null ? Collections.emptySet() : refresh.getScopes();
        if (!authorizedScopes.containsAll(scopes)) {
            throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_SCOPE);
        }
        if (scopes.isEmpty()) {
            scopes = authorizedScopes;
        }

        DPoPProofValidator.Result proof = verifyProof(refresh, authorization.getAttribute(DelegatedAuthorization.ATTRIBUTE_JKT));

        Authentication principal = authorization.getAttribute(Principal.class.getName());
        DefaultOAuth2TokenContext.Builder context = DefaultOAuth2TokenContext.builder()
                .registeredClient(client)
                .principal(principal)
                .authorizationServerContext(AuthorizationServerContextHolder.getContext())
                .authorization(authorization)
                .authorizedScopes(scopes)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .authorizationGrant(refresh)
                .put(OAuth2TokenContext.DPOP_PROOF_KEY, proof.proof());
        OAuth2Authorization.Builder updated = OAuth2Authorization.from(authorization);

        OAuth2TokenContext accessTokenContext = context.tokenType(OAuth2TokenType.ACCESS_TOKEN).build();
        OAuth2Token generatedAccessToken = tokenGenerator.generate(accessTokenContext);
        if (generatedAccessToken == null) {
            throw DelegatedAuthorization.serverError("the token generator failed to generate the access token");
        }
        OAuth2AccessToken accessToken = DelegatedAuthorization.addAccessToken(updated, generatedAccessToken, accessTokenContext);

        OAuth2TokenContext refreshTokenContext = context.tokenType(OAuth2TokenType.REFRESH_TOKEN).authorization(updated.build()).build();
        if (!(tokenGenerator.generate(refreshTokenContext) instanceof OAuth2RefreshToken generated)) {
            throw DelegatedAuthorization.serverError("the token generator failed to generate the refresh token");
        }
        OAuth2RefreshToken refreshToken = DelegatedAuthorization.clampRefreshToken(generated, deadline);
        updated.refreshToken(refreshToken);
        authorizationService.save(updated.build());

        return new OAuth2AccessTokenAuthenticationToken(client, clientPrincipal, accessToken, refreshToken, Collections.emptyMap());
    }

    private DPoPProofValidator.Result verifyProof(OAuth2RefreshTokenAuthenticationToken refresh, String jkt) {
        Map<String, Object> parameters = refresh.getAdditionalParameters();
        String proof = (String) parameters.get("dpop_proof");
        if (StringUtils.isBlank(proof)) {
            throw DelegatedAuthorization.invalidDPoPProof("a DPoP proof is required");
        }
        String path = DelegatedAuthorization.targetPath(parameters.get("dpop_target_uri"));
        if (path == null) {
            throw DelegatedAuthorization.invalidDPoPProof("the target of the request is unknown");
        }
        try {
            return proofValidator.validate(proof, (String) parameters.get("dpop_method"), path, null, false, jkt);
        } catch (DPoPProofException e) {
            log.warn("DPoP proof of a refresh rejected: {}", e.getMessage());
            throw DelegatedAuthorization.invalidDPoPProof(e.getMessage());
        }
    }
}
