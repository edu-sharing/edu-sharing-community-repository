package org.edu_sharing.spring.security.server.oauth2.delegated;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * What the authorization of a delegated access (EDUC-5, the access of a connector to one node) carries, and the steps the token exchange and the
 * refresh have in common.
 * <p>
 * The values are plain strings, numbers and lists: they are stored with the authorization ({@code oauth2_authorization}) as JSON.
 */
public final class DelegatedAuthorization {

    /** The node the access is restricted to. */
    public static final String ATTRIBUTE_NODE = "edu-sharing.delegated.node";
    /** The actions the access is restricted to, a list of strings. */
    public static final String ATTRIBUTE_ACTIONS = "edu-sharing.delegated.actions";
    /** The thumbprint of the DPoP key the tokens are bound to. */
    public static final String ATTRIBUTE_JKT = "edu-sharing.delegated.jkt";
    /**
     * When the first tokens were issued: epoch seconds, as a string (a number would come back from the JSON of the stored authorization with a type
     * id that the type validator of the mapper refuses). The refresh token never lives longer than {@link #MAX_REFRESH_LIFETIME} after it.
     */
    public static final String ATTRIBUTE_FIRST_ISSUED_AT = "edu-sharing.delegated.first-issued-at";

    /** The longest a connector can keep refreshing, counted from the first issuance. */
    public static final Duration MAX_REFRESH_LIFETIME = Duration.ofHours(8);

    private DelegatedAuthorization() {
    }

    /** Whether the authorization was made by the token exchange of a launch token. */
    public static boolean isDelegated(OAuth2Authorization authorization) {
        return authorization != null && authorization.getAttribute(ATTRIBUTE_JKT) != null && authorization.getAttribute(ATTRIBUTE_NODE) != null;
    }

    /** The end of the refresh lifetime: never later than {@link #MAX_REFRESH_LIFETIME} after the first issuance. */
    public static Instant refreshDeadline(OAuth2Authorization authorization) {
        String firstIssuedAt = authorization.getAttribute(ATTRIBUTE_FIRST_ISSUED_AT);
        try {
            return Instant.ofEpochSecond(Long.parseLong(firstIssuedAt)).plus(MAX_REFRESH_LIFETIME);
        } catch (NumberFormatException e) {
            // unknown: treated as long ago, so that the refresh is refused
            return Instant.EPOCH;
        }
    }

    /**
     * The refresh token with its expiry cut to {@code deadline}: expiry = min(configured, deadline).
     */
    public static OAuth2RefreshToken clampRefreshToken(OAuth2RefreshToken token, Instant deadline) {
        Instant expiresAt = token.getExpiresAt() == null || token.getExpiresAt().isAfter(deadline) ? deadline : token.getExpiresAt();
        return new OAuth2RefreshToken(token.getTokenValue(), token.getIssuedAt(), expiresAt);
    }

    /**
     * Adds the generated access token to the authorization, with the metadata Spring keeps for a token (as {@code
     * OAuth2AuthenticationProviderUtils} does, which is not accessible).
     *
     * @return the access token, a DPoP token
     */
    static OAuth2AccessToken addAccessToken(OAuth2Authorization.Builder builder, OAuth2Token generated, OAuth2TokenContext context) {
        return addAccessToken(builder, generated, context, true);
    }

    /**
     * As {@link #addAccessToken(OAuth2Authorization.Builder, OAuth2Token, OAuth2TokenContext)}, but a token without {@code cnf.jkt} is a bearer
     * token instead of an error when {@code requireKey} is false.
     *
     * @return the access token, a DPoP token if it is bound to a key, else a bearer token
     */
    public static OAuth2AccessToken addAccessToken(OAuth2Authorization.Builder builder, OAuth2Token generated, OAuth2TokenContext context,
                                                   boolean requireKey) {
        if (!(generated instanceof ClaimAccessor claimAccessor)) {
            throw serverError("the access token is no JWT");
        }
        Map<String, Object> cnf = claimAccessor.getClaimAsMap("cnf");
        boolean bound = cnf != null && cnf.containsKey("jkt");
        if (!bound && requireKey) {
            throw serverError("the access token is not bound to the key of the proof");
        }
        OAuth2AccessToken accessToken = new OAuth2AccessToken(bound ? OAuth2AccessToken.TokenType.DPOP : OAuth2AccessToken.TokenType.BEARER,
                generated.getTokenValue(), generated.getIssuedAt(), generated.getExpiresAt(), context.getAuthorizedScopes());
        OAuth2TokenFormat format = context.getRegisteredClient().getTokenSettings().getAccessTokenFormat();
        builder.token(accessToken, metadata -> {
            metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claimAccessor.getClaims());
            metadata.put(OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, false);
            metadata.put(OAuth2TokenFormat.class.getName(), format.getValue());
        });
        return accessToken;
    }

    /** The client the token request was authenticated as. */
    public static OAuth2ClientAuthenticationToken authenticatedClient(Authentication grant) {
        if (grant.getPrincipal() instanceof OAuth2ClientAuthenticationToken client && client.isAuthenticated()) {
            return client;
        }
        throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
    }

    /** The path of the request the DPoP proof of a token request belongs to (the {@code dpop_target_uri} Spring puts into the grant). */
    public static String targetPath(Object targetUri) {
        try {
            if (targetUri instanceof String uri && !uri.isBlank()) {
                String path = new URI(uri).getRawPath();
                return path == null || path.isEmpty() ? "/" : path;
            }
        } catch (URISyntaxException e) {
            // handled as no target
        }
        return null;
    }

    public static OAuth2AuthenticationException invalidGrant(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, description, null));
    }

    public static OAuth2AuthenticationException invalidDPoPProof(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_DPOP_PROOF, description, null));
    }

    public static OAuth2AuthenticationException serverError(String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, description, null));
    }
}
