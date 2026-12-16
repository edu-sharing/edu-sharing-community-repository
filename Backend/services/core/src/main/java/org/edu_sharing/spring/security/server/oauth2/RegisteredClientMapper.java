package org.edu_sharing.spring.security.server.oauth2;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Maps a client of {@code security.authentication.oauth2.clients} to a {@link RegisteredClient}. Kept apart from the repository so that other
 * sources of clients (Client ID Metadata Documents, later) can build their clients the same way.
 */
@Slf4j
final class RegisteredClientMapper {

    /** Lifetime of the access token of a connector client (private_key_jwt with token exchange) unless configured. */
    static final Duration CONNECTOR_ACCESS_TOKEN_TIME_TO_LIVE = Duration.ofMinutes(5);
    static final String DEFAULT_TOKEN_ENDPOINT_SIGNING_ALGORITHM = "ES256";

    private RegisteredClientMapper() {
    }

    /**
     * @param restAudience the audience of the REST API of this repository ({@link ResourceBinding#restAudience}), which no client may
     *                     list as resource; null if it is not known
     * @throws IllegalArgumentException if the client is misconfigured, e.g. a {@code private_key_jwt} client without {@code jwkSetUrl}, or
     *                                  lists an invalid {@code resources} entry
     */
    static RegisteredClient toRegisteredClient(OAuth2Config.Client c, String restAudience) {
        RegisteredClient.Builder builder = RegisteredClient.withId(c.getClientId())
                .clientId(c.getClientId())
                .clientAuthenticationMethod(new ClientAuthenticationMethod(c.getClientAuthenticationMethod()));
        if (!c.getClientSecret().isEmpty()) {
            if (c.isPublicClient()) {
                log.warn("client {} authenticates with \"none\" but has a clientSecret configured, ignoring "
                        + "the secret - a public client cannot keep one", c.getClientId());
            } else if (c.isPrivateKeyJwtClient()) {
                log.warn("client {} authenticates with \"private_key_jwt\" but has a clientSecret configured, ignoring "
                        + "the secret - it proves itself with its key", c.getClientId());
            } else {
                builder.clientSecret(c.getClientSecret());
            }
        }

        // a public client holds no secret, so the code verifier is the only thing tying the token request
        // back to whoever started the flow. the same goes for a client matching its redirect uri by
        // pattern: pkce is what keeps a code that reached the wrong url from being worth anything
        boolean requireProofKey = c.isRequireProofKey() || c.isPublicClient() || !c.getRedirectUriPatterns().isEmpty();
        if (requireProofKey && !c.isRequireProofKey()) {
            log.info("enforcing pkce for oauth2 client {} ({})", c.getClientId(),
                    c.isPublicClient() ? "public client" : "uses redirectUriPatterns");
        }
        ClientSettings.Builder clientSettings = ClientSettings.builder()
                .requireAuthorizationConsent(c.isRequireConsent())
                .requireProofKey(requireProofKey);
        if (!c.getRedirectUriPatterns().isEmpty()) {
            clientSettings.setting(RedirectUriPatternValidator.SETTING_REDIRECT_URI_PATTERNS,
                    List.copyOf(c.getRedirectUriPatterns()));
        }
        List<String> resources = validResources(c, restAudience);
        if (!resources.isEmpty()) {
            clientSettings.setting(ResourceBinding.SETTING_RESOURCES, resources);
        }
        List<String> exchangeFrom = validExchangeFrom(c, restAudience);
        if (!exchangeFrom.isEmpty()) {
            clientSettings.setting(ResourceBinding.SETTING_EXCHANGE_FROM, exchangeFrom);
        }
        if (c.isPrivateKeyJwtClient()) {
            clientSettings.jwkSetUrl(validJwkSetUrl(c));
            clientSettings.tokenEndpointAuthenticationSigningAlgorithm(signingAlgorithm(c));
        }
        boolean forceRefreshToken = resolveForceRefreshToken(c);
        if (forceRefreshToken) {
            clientSettings.setting(PublicClientRefreshTokenGenerator.SETTING_FORCE_REFRESH_TOKEN, true);
        }
        builder.clientSettings(clientSettings.build());

        Set<String> redirectUris = c.getAllRedirectUris();
        if (redirectUris.isEmpty() && !c.getRedirectUriPatterns().isEmpty()) {
            redirectUris = Set.of(RedirectUriPatternValidator.PATTERN_ONLY_REDIRECT_URI);
        }
        redirectUris.forEach(builder::redirectUri);

        TokenSettings.Builder tokenSettings = TokenSettings.builder();
        if (forceRefreshToken) {
            // rfc 9700 allows a refresh token for a public client only when it is rotated or sender
            // constrained, so rotation comes with the opt-in instead of being a knob that can be left off
            tokenSettings.reuseRefreshTokens(false);
        }
        boolean connector = isConnector(c);
        if (connector) {
            // the refresh token of a connector is rotated with every use and, like the access token, bound to the key of the connector
            tokenSettings.reuseRefreshTokens(false);
        }
        if (!c.getAccessTokenExpires().isEmpty()) {
            tokenSettings.accessTokenTimeToLive(Duration.parse(c.getAccessTokenExpires()));
        } else if (connector) {
            tokenSettings.accessTokenTimeToLive(CONNECTOR_ACCESS_TOKEN_TIME_TO_LIVE);
        }
        if (!c.getRefreshTokenExpires().isEmpty()) {
            tokenSettings.refreshTokenTimeToLive(Duration.parse(c.getRefreshTokenExpires()));
        }
        builder.tokenSettings(tokenSettings.build());
        c.getAuthorizationGrantTypes().forEach(gt -> builder.authorizationGrantType(new AuthorizationGrantType(gt)));
        c.getScopes().forEach(builder::scope);
        return builder.build();
    }

    /**
     * A client of a connector: it proves itself with its key and may exchange a launch token. A client with {@code exchangeFrom} exchanges
     * access tokens of resources instead (F-002) and is no connector.
     */
    private static boolean isConnector(OAuth2Config.Client c) {
        return c.isPrivateKeyJwtClient()
                && c.getAuthorizationGrantTypes().contains(AuthorizationGrantType.TOKEN_EXCHANGE.getValue())
                && (c.getExchangeFrom() == null || c.getExchangeFrom().isEmpty());
    }

    /**
     * The {@code exchangeFrom} of the client (F-002): each an absolute http(s) url without fragment, none the REST audience; the client must be
     * confidential ({@code private_key_jwt} or {@code client_secret_basic}), have the token exchange grant and no {@code resources}.
     */
    private static List<String> validExchangeFrom(OAuth2Config.Client c, String restAudience) {
        if (c.getExchangeFrom() == null || c.getExchangeFrom().isEmpty()) {
            return List.of();
        }
        if (!c.isPrivateKeyJwtClient() && !ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue().equals(c.getClientAuthenticationMethod())) {
            throw new IllegalArgumentException("exchangeFrom needs a confidential client (private_key_jwt or client_secret_basic)");
        }
        if (!c.getAuthorizationGrantTypes().contains(AuthorizationGrantType.TOKEN_EXCHANGE.getValue())) {
            throw new IllegalArgumentException("exchangeFrom needs the token exchange grant");
        }
        if (c.getResources() != null && !c.getResources().isEmpty()) {
            throw new IllegalArgumentException("a client cannot have both resources and exchangeFrom");
        }
        for (String entry : c.getExchangeFrom()) {
            if (entry != null && entry.equals(restAudience)) {
                throw new IllegalArgumentException("exchangeFrom must not contain the REST audience " + restAudience);
            }
            checkResourceUrl(entry, "an exchangeFrom entry");
        }
        return List.copyOf(c.getExchangeFrom());
    }

    private static void checkResourceUrl(String resource, String what) {
        try {
            URI uri = resource == null ? null : new URI(resource);
            if (uri == null || !uri.isAbsolute() || (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException(what + " must be an absolute http(s) url without fragment: " + resource);
            }
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException(what + " is not a url: " + resource, e);
        }
    }

    /**
     * The {@code resources} of the client: each an absolute http(s) url without fragment (RFC 8707), none the REST audience, and none at all for
     * a connector.
     */
    private static List<String> validResources(OAuth2Config.Client c, String restAudience) {
        if (c.getResources() == null || c.getResources().isEmpty()) {
            return List.of();
        }
        if (isConnector(c)) {
            throw new IllegalArgumentException("a connector client cannot have resources");
        }
        for (String resource : c.getResources()) {
            if (resource != null && resource.equals(restAudience)) {
                throw new IllegalArgumentException("resources must not contain the REST audience " + restAudience);
            }
            checkResourceUrl(resource, "a resource");
        }
        return List.copyOf(c.getResources());
    }

    private static String validJwkSetUrl(OAuth2Config.Client c) {
        String url = c.getJwkSetUrl();
        if (StringUtils.isBlank(url)) {
            throw new IllegalArgumentException("the client uses private_key_jwt and needs a jwkSetUrl");
        }
        try {
            URI uri = new URI(url.trim());
            if ((!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) || uri.getHost() == null) {
                throw new IllegalArgumentException("jwkSetUrl must be a http(s) url: " + url);
            }
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("jwkSetUrl is not a url: " + url, e);
        }
        return url.trim();
    }

    private static SignatureAlgorithm signingAlgorithm(OAuth2Config.Client c) {
        String name = StringUtils.defaultIfBlank(c.getTokenEndpointAuthenticationSigningAlgorithm(), DEFAULT_TOKEN_ENDPOINT_SIGNING_ALGORITHM);
        SignatureAlgorithm algorithm = SignatureAlgorithm.from(name.trim());
        if (algorithm == null) {
            throw new IllegalArgumentException("tokenEndpointAuthenticationSigningAlgorithm " + name + " is not a signature algorithm");
        }
        return algorithm;
    }

    /**
     * Whether {@code forceRefreshToken} actually takes effect, warning about the combinations where it
     * does nothing. Resolved once so that the opt-in and the rotation that belongs to it cannot drift
     * apart.
     */
    private static boolean resolveForceRefreshToken(OAuth2Config.Client c) {
        if (!c.isForceRefreshToken()) {
            return false;
        }
        if (!c.isPublicClient()) {
            log.warn("oauth2 client {} sets forceRefreshToken but is not public, the setting has no effect "
                    + "- a client authenticating with a secret already receives one", c.getClientId());
            return false;
        }
        if (!c.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN.getValue())) {
            log.warn("oauth2 client {} sets forceRefreshToken but does not list refresh_token in "
                    + "authorizationGrantTypes, so no refresh token is ever requested", c.getClientId());
            return false;
        }
        return true;
    }
}
