package org.edu_sharing.spring.security.server.oauth2;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;

import java.util.List;

/**
 * The only provider of the token endpoint for the token exchange grant (F-002): it asks the handlers of this repository (the launch token
 * exchange of a connector, the exchange of a resource-bound access token) one after the other and takes the first answer; an exception of a
 * handler ends the request. Spring's standard exchange, which accepted any active access token, is not part of the list.
 * <p>
 * An exchange that no handler takes is refused with {@code invalid_request}. This is the last step of the chain and not a provider of its
 * own behind the others, because the {@code ProviderManager} swallows the exception of a provider and goes on: a provider behind the others
 * would replace the error of the refusing handler by its own, and the {@code ProviderManager} would answer a request without any provider with
 * a {@code ProviderNotFoundException}.
 */
public final class TokenExchangeProviderChain implements AuthenticationProvider {

    private final List<AuthenticationProvider> handlers;

    public TokenExchangeProviderChain(List<AuthenticationProvider> handlers) {
        this.handlers = List.copyOf(handlers);
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        for (AuthenticationProvider handler : handlers) {
            Authentication result = handler.authenticate(authentication);
            if (result != null) {
                return result;
            }
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
                "this token exchange is not supported", null));
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2TokenExchangeAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
