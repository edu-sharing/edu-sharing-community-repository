package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientMapper;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationGrantAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;

/**
 * Checks the {@code resource} parameter (RFC 8707) of a token request for the grants {@code authorization_code} and {@code refresh_token}
 * (F-001): it may be omitted or be exactly the resource granted in the authorization request, and there must be at most one. A client of a
 * Client ID Metadata Document (F-005 AC-46) must send it.
 * Everything else is answered with {@code invalid_target} (HTTP 400).
 * <p>
 * Spring Authorization Server 7.0.0 has no validator hook on the token providers, and an exception thrown by a provider in front of the others
 * would be swallowed: the {@code ProviderManager} remembers an {@code AuthenticationException} and goes on with the next provider, which would
 * still issue the token. So the check is put <em>inside</em> the providers that issue tokens for these grants: {@link #wrap} returns a decorator
 * that runs the check and only then calls the provider, see {@link #wrapAll}. The audience of the token is set by
 * {@link ResourceAudienceTokenCustomizer} from the granted resource, not from the request.
 */
public final class ResourceTokenRequestValidator implements AuthenticationProvider {

    private final OAuth2AuthorizationService authorizationService;

    public ResourceTokenRequestValidator(OAuth2AuthorizationService authorizationService) {
        this.authorizationService = authorizationService;
    }

    /**
     * Replaces every provider of the list that handles the code exchange or the refresh by a decorator that checks the resource first.
     */
    public static void wrapAll(java.util.List<AuthenticationProvider> providers, OAuth2AuthorizationService authorizationService) {
        ResourceTokenRequestValidator validator = new ResourceTokenRequestValidator(authorizationService);
        providers.replaceAll(validator::wrap);
    }

    /** The provider itself if it handles neither grant. */
    public AuthenticationProvider wrap(AuthenticationProvider delegate) {
        if (!delegate.supports(OAuth2AuthorizationCodeAuthenticationToken.class) && !delegate.supports(OAuth2RefreshTokenAuthenticationToken.class)) {
            return delegate;
        }
        return new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) throws AuthenticationException {
                if (ResourceTokenRequestValidator.this.supports(authentication.getClass())) {
                    ResourceTokenRequestValidator.this.authenticate(authentication);
                }
                return delegate.authenticate(authentication);
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return delegate.supports(authentication);
            }
        };
    }

    /**
     * Throws {@code invalid_target} for a request that is refused; returns {@code null} for one that passes, so that the caller goes on. Does not
     * issue anything.
     */
    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2AuthorizationGrantAuthenticationToken grant = (OAuth2AuthorizationGrantAuthenticationToken) authentication;
        Object requested = grant.getAdditionalParameters().get(ResourceBinding.PARAMETER);
        if (requested == null) {
            if (grant.getPrincipal() instanceof OAuth2ClientAuthenticationToken client
                    && ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(client.getRegisteredClient())) {
                // F-005 AC-46: the MCP specification requires the resource on the token request of these clients
                throw invalidTarget("the client must send a resource");
            }
            return null;
        }
        if (!(requested instanceof String resource)) {
            // more than one resource parameter
            throw invalidTarget("only one resource parameter is supported");
        }
        OAuth2Authorization authorization = findAuthorization(grant);
        if (authorization == null || !belongsToClient(grant, authorization)) {
            // not ours to judge: the provider that issues the token answers with invalid_grant
            return null;
        }
        String granted = ResourceBinding.grantedResource(authorization);
        if (granted == null) {
            throw invalidTarget("the authorization has no granted resource");
        }
        if (!granted.equals(resource)) {
            throw invalidTarget("the resource is not the granted one");
        }
        return null;
    }

    private OAuth2Authorization findAuthorization(OAuth2AuthorizationGrantAuthenticationToken grant) {
        if (grant instanceof OAuth2AuthorizationCodeAuthenticationToken code) {
            return authorizationService.findByToken(code.getCode(), new OAuth2TokenType(OAuth2ParameterNames.CODE));
        }
        if (grant instanceof OAuth2RefreshTokenAuthenticationToken refresh) {
            return authorizationService.findByToken(refresh.getRefreshToken(), OAuth2TokenType.REFRESH_TOKEN);
        }
        return null;
    }

    private static boolean belongsToClient(OAuth2AuthorizationGrantAuthenticationToken grant, OAuth2Authorization authorization) {
        return grant.getPrincipal() instanceof OAuth2ClientAuthenticationToken client
                && client.getRegisteredClient() != null
                && client.getRegisteredClient().getId().equals(authorization.getRegisteredClientId());
    }

    private static OAuth2AuthenticationException invalidTarget(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(ResourceBinding.INVALID_TARGET, description, ResourceBinding.INVALID_TARGET_URI));
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2AuthorizationCodeAuthenticationToken.class.isAssignableFrom(authentication)
                || OAuth2RefreshTokenAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
