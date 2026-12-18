package org.edu_sharing.spring.security.server.oauth2;

import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataRegisteredClientMapper;
import org.edu_sharing.spring.security.server.oauth2.persistence.AlfrescoOAuth2AuthorizationService;
import org.edu_sharing.spring.security.server.oauth2.persistence.RefreshHandover;
import org.edu_sharing.spring.security.server.oauth2.persistence.RotatedRefreshTokenReuseException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2DeviceCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.function.Supplier;

/**
 * The rules around the refresh token of a client that cannot keep a secret (F-008 AC-12 to AC-19), besides rotation (which the client settings
 * configure). They apply to every client of a client metadata document (F-005) and every static client with the method {@code none}, see
 * {@link #isPublicClient}:
 * <ul>
 *   <li>the presentation of any rotated refresh token revokes the authorization (AC-47), see {@link RotatedRefreshTokens}; of two concurrent
 *       requests with the same token only one gets tokens, the other counts as reuse (AC-13);</li>
 *   <li>the maximum age counted from the grant (AC-15, AC-48), next to the sliding expiry of the token itself (AC-49);</li>
 * </ul>
 * and for every client:
 * <ul>
 *   <li>an authorization made with {@code private_key_jwt} is not refreshed by a request with {@code none} (AC-18, AC-19).</li>
 * </ul>
 * All answer {@code invalid_grant}. Like {@link ResourceTokenRequestValidator}, the check runs <em>inside</em> the providers that handle the
 * grants, see {@link #wrapAll}: an exception of a provider of its own would be swallowed by the {@code ProviderManager}. The same wrapper hands
 * the hash of the refresh token presented and the method the client authenticated with to the storage service around the call of the provider
 * and clears them afterwards, see {@link RefreshHandover}.
 */
@Slf4j
public final class RefreshTokenGuard {

    /**
     * The optional setting of a static client with the maximum age of its refresh tokens (F-008 AC-15), a {@link Duration}; without it the
     * configuration {@code publicClientRefreshTokenMaxAge} counts.
     */
    public static final String SETTING_REFRESH_TOKEN_MAX_AGE = "edu_sharing.refresh_token_max_age";

    private final OAuth2AuthorizationService authorizationService;
    private final Supplier<Duration> defaultMaxAge;
    private final Clock clock;

    /**
     * @param defaultMaxAge the {@code publicClientRefreshTokenMaxAge} of the configuration, asked for on every refresh so that a refreshed
     *                      configuration counts
     */
    public RefreshTokenGuard(OAuth2AuthorizationService authorizationService, Supplier<Duration> defaultMaxAge, Clock clock) {
        this.authorizationService = authorizationService;
        this.defaultMaxAge = defaultMaxAge;
        this.clock = clock;
    }

    /**
     * F-008 AC-12: whether the rotated refresh tokens of the client are remembered and their age is limited: a client of a client metadata
     * document, or a static client that authenticates with {@code none}.
     */
    public static boolean isPublicClient(RegisteredClient client) {
        return ClientIdMetadataRegisteredClientMapper.isClientIdMetadataClient(client)
                || client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE);
    }

    /** Wraps every provider of the list that handles the refresh grant, the code exchange or the device code grant. */
    public void wrapAll(List<AuthenticationProvider> providers) {
        providers.replaceAll(this::wrap);
    }

    /** The provider itself if it handles none of the grants. */
    public AuthenticationProvider wrap(AuthenticationProvider delegate) {
        boolean refresh = delegate.supports(OAuth2RefreshTokenAuthenticationToken.class);
        boolean firstToken = delegate.supports(OAuth2AuthorizationCodeAuthenticationToken.class)
                || delegate.supports(OAuth2DeviceCodeAuthenticationToken.class);
        if (!refresh && !firstToken) {
            return delegate;
        }
        return new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) throws AuthenticationException {
                if (authentication instanceof OAuth2RefreshTokenAuthenticationToken request) {
                    return refresh(request, delegate);
                }
                if (authentication.getPrincipal() instanceof OAuth2ClientAuthenticationToken client) {
                    // the code and the device code grant: the method is stored with the authorization when it gets its first refresh token
                    return RefreshHandover.around(null, method(client), () -> delegate.authenticate(authentication));
                }
                return delegate.authenticate(authentication);
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return delegate.supports(authentication);
            }
        };
    }

    private Authentication refresh(OAuth2RefreshTokenAuthenticationToken request, AuthenticationProvider delegate) {
        check(request);
        if (!(request.getPrincipal() instanceof OAuth2ClientAuthenticationToken client)) {
            return delegate.authenticate(request);
        }
        try {
            return RefreshHandover.around(RefreshHandover.hash(request.getRefreshToken()), method(client), () -> delegate.authenticate(request));
        } catch (RotatedRefreshTokenReuseException e) {
            // F-008 AC-13: a concurrent request with the same token won, or the token was used before; its transaction is rolled back, the
            // revocation runs in a new one
            RegisteredClient registeredClient = client.getRegisteredClient();
            if (authorizationService instanceof RotatedRefreshTokens rotated) {
                rotated.revokeIfRotated(request.getRefreshToken(), registeredClient.getId());
            }
            log.warn("a refresh token of client {} that was already rotated was presented; the authorization and the authorizations "
                    + "exchanged from it are revoked", registeredClient.getClientId());
            throw invalidGrant("the refresh token was already used");
        }
    }

    private static String method(OAuth2ClientAuthenticationToken client) {
        return client.getClientAuthenticationMethod() == null ? null : client.getClientAuthenticationMethod().getValue();
    }

    /** Throws {@code invalid_grant} if the refresh token must not be used. */
    void check(OAuth2RefreshTokenAuthenticationToken request) {
        if (!(request.getPrincipal() instanceof OAuth2ClientAuthenticationToken principal)) {
            return;
        }
        RegisteredClient client = principal.getRegisteredClient();
        String token = request.getRefreshToken();
        boolean publicClient = isPublicClient(client);
        if (publicClient && authorizationService instanceof RotatedRefreshTokens rotated && rotated.revokeIfRotated(token, client.getId())) {
            log.warn("a refresh token of client {} that was already rotated was presented; the authorization and the authorizations "
                    + "exchanged from it are revoked", client.getClientId());
            throw invalidGrant("the refresh token was already used");
        }
        OAuth2Authorization authorization = authorizationService.findByToken(token, OAuth2TokenType.REFRESH_TOKEN);
        if (authorization == null || !client.getId().equals(authorization.getRegisteredClientId())) {
            // not ours to judge: the provider that refreshes answers with invalid_grant
            return;
        }
        checkAuthenticationMethod(principal, client, authorization);
        if (publicClient) {
            checkAge(client, authorization);
        }
    }

    /** F-008 AC-18, AC-19: the method the client authenticated with when it got the authorization is not given up for {@code none}. */
    private void checkAuthenticationMethod(OAuth2ClientAuthenticationToken principal, RegisteredClient client, OAuth2Authorization authorization) {
        if (!ClientAuthenticationMethod.NONE.equals(principal.getClientAuthenticationMethod())) {
            return;
        }
        String bound = authorization.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_CLIENT_AUTHENTICATION_METHOD);
        boolean refused = bound == null
                ? client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                : ClientAuthenticationMethod.PRIVATE_KEY_JWT.getValue().equals(bound);
        if (refused) {
            log.info("a refresh of client {} without client authentication is refused: the authorization needs the key of the client",
                    client.getClientId());
            throw invalidGrant("the refresh token needs the client authentication it was issued with");
        }
    }

    /** F-008 AC-15, AC-48, AC-55: the age since the grant; an authorization whose start is not known is refused. */
    private void checkAge(RegisteredClient client, OAuth2Authorization authorization) {
        Duration maxAge = maxAge(client);
        Instant start = authorizedAt(authorization);
        if (start == null || !clock.instant().isBefore(start.plus(maxAge))) {
            log.info("the refresh token of client {} is older than {} since the authorization (or the authorization is of unknown age) and is refused; "
                    + "the authorization is removed", client.getClientId(), maxAge);
            authorizationService.remove(authorization);
            throw invalidGrant("the refresh token is expired");
        }
    }

    private Duration maxAge(RegisteredClient client) {
        Duration own = client.getClientSettings().getSetting(SETTING_REFRESH_TOKEN_MAX_AGE);
        return own != null ? own : defaultMaxAge.get();
    }

    /**
     * The start of the age: {@code edu_sharing.authorized_at} (AC-17); without it, the issue time of the authorization code, which stays in the
     * authorization for good and which a refresh keeps (AC-55). Null if neither is there.
     */
    private static Instant authorizedAt(OAuth2Authorization authorization) {
        String authorizedAt = authorization.getAttribute(AlfrescoOAuth2AuthorizationService.ATTRIBUTE_AUTHORIZED_AT);
        if (authorizedAt != null) {
            try {
                return Instant.parse(authorizedAt);
            } catch (DateTimeParseException e) {
                return null;
            }
        }
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        return code == null ? null : code.getToken().getIssuedAt();
    }

    private static OAuth2AuthenticationException invalidGrant(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, description,
                "https://datatracker.ietf.org/doc/html/rfc6749#section-5.2"));
    }
}
