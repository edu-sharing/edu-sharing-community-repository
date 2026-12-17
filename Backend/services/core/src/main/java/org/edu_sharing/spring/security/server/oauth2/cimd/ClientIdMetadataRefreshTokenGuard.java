package org.edu_sharing.spring.security.server.oauth2.cimd;

import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/**
 * The two rules a refresh token of a client of a Client ID Metadata Document has besides rotation (which the client settings configure, F-005
 * AC-49):
 * <ul>
 *   <li>AC-50: it is valid for {@code refreshTokenMaxAge} at the most, counted from the authorization and not extended by refreshing. The start
 *       is the issue time of the authorization code of the authorization: the code stays in the authorization for good (it is only invalidated)
 *       and a refresh keeps it, whereas every refresh token is new. An authorization without a code (not made by the code flow) counts from the
 *       issue time of its current refresh token.</li>
 *   <li>AC-51: the presentation of the refresh token rotated last revokes the whole authorization, see {@link RotatedRefreshTokens}.</li>
 * </ul>
 * Both answer {@code invalid_grant}. Clients of the configuration are not touched. Like {@link org.edu_sharing.spring.security.server.oauth2
 * .ResourceTokenRequestValidator}, the check runs <em>inside</em> the providers that handle the refresh grant, see {@link #wrapAll}: an
 * exception of a provider of its own would be swallowed by the {@code ProviderManager}.
 */
@Slf4j
public final class ClientIdMetadataRefreshTokenGuard {

    private final OAuth2AuthorizationService authorizationService;
    private final Supplier<Duration> maxAge;
    private final Clock clock;

    /**
     * @param maxAge the {@code refreshTokenMaxAge} of the configuration, asked for on every refresh so that a refreshed configuration counts
     */
    public ClientIdMetadataRefreshTokenGuard(OAuth2AuthorizationService authorizationService, Supplier<Duration> maxAge, Clock clock) {
        this.authorizationService = authorizationService;
        this.maxAge = maxAge;
        this.clock = clock;
    }

    /** Wraps every provider of the list that handles the refresh grant. */
    public void wrapAll(List<AuthenticationProvider> providers) {
        providers.replaceAll(this::wrap);
    }

    /** The provider itself if it does not handle the refresh grant. */
    public AuthenticationProvider wrap(AuthenticationProvider delegate) {
        if (!delegate.supports(OAuth2RefreshTokenAuthenticationToken.class)) {
            return delegate;
        }
        return new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) throws AuthenticationException {
                if (authentication instanceof OAuth2RefreshTokenAuthenticationToken refresh) {
                    check(refresh);
                }
                return delegate.authenticate(authentication);
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return delegate.supports(authentication);
            }
        };
    }

    /** Throws {@code invalid_grant} if the refresh token of a client of a client metadata document must not be used. */
    void check(OAuth2RefreshTokenAuthenticationToken request) {
        if (!(request.getPrincipal() instanceof OAuth2ClientAuthenticationToken principal)
                || !ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(principal.getRegisteredClient())) {
            return;
        }
        RegisteredClient client = principal.getRegisteredClient();
        String token = request.getRefreshToken();
        if (authorizationService instanceof RotatedRefreshTokens rotated && rotated.revokeIfRotated(token, client.getId())) {
            log.warn("a refresh token of client {} that was already rotated was presented; the authorization and the authorizations "
                    + "exchanged from it are revoked", client.getClientId());
            throw invalidGrant("the refresh token was already used");
        }
        OAuth2Authorization authorization = authorizationService.findByToken(token, OAuth2TokenType.REFRESH_TOKEN);
        if (authorization == null || !client.getId().equals(authorization.getRegisteredClientId())) {
            // not ours to judge: the provider that refreshes answers with invalid_grant
            return;
        }
        Instant start = authorizedAt(authorization);
        if (start != null && !clock.instant().isBefore(start.plus(maxAge.get()))) {
            log.info("the refresh token of client {} is older than {} since the authorization and is refused", client.getClientId(), maxAge.get());
            throw invalidGrant("the refresh token is expired");
        }
    }

    private static Instant authorizedAt(OAuth2Authorization authorization) {
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        if (code != null && code.getToken().getIssuedAt() != null) {
            return code.getToken().getIssuedAt();
        }
        OAuth2Authorization.Token<OAuth2RefreshToken> refresh = authorization.getRefreshToken();
        return refresh == null ? null : refresh.getToken().getIssuedAt();
    }

    private static OAuth2AuthenticationException invalidGrant(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, description,
                "https://datatracker.ietf.org/doc/html/rfc6749#section-5.2"));
    }
}
