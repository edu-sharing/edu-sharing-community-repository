package org.edu_sharing.spring.security.server.oauth2.config;

import com.typesafe.config.Optional;
import lombok.Data;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Data
public class OAuth2Config {

    boolean enabled;
    List<Client> clients;

    /**
     * external issuers whose access tokens are accepted as bearer tokens, see
     * {@code security.authentication.oauth2.trustedIssuers} in edu-sharing.reference.conf
     */
    @Optional
    List<TrustedIssuer> trustedIssuers = new ArrayList<>();

    /**
     * the allow-list of Client ID Metadata Documents (F-005), see {@code security.authentication.oauth2.clientIdMetadataDocuments} in
     * edu-sharing.reference.conf
     */
    @Optional
    ClientIdMetadataDocuments clientIdMetadataDocuments = new ClientIdMetadataDocuments();

    /**
     * how long a refresh token of a client that cannot keep a secret (a client of a client metadata document, a static client with the method
     * {@code none}) is valid at the longest, counted from the authorization; a static client can set {@link Client#refreshTokenMaxAge}
     * (F-008 AC-15). Replaces {@code clientIdMetadataDocuments.refreshTokenMaxAge}, which is ignored (F-008 AC-16)
     */
    @Optional
    Duration publicClientRefreshTokenMaxAge = Duration.ofDays(30);

    /**
     * where single use of tokens, proofs and client assertions is tracked: {@code auto} (Redis if {@code conf/redisson.yaml} exists, else the
     * memory of the node, which a cluster refuses), {@code redis} or {@code memory} (F-008 AC-27 to AC-32). Only read with the authorization
     * server enabled
     */
    @Optional
    String replayStore = "auto";

    @Data
    public static final class ClientIdMetadataDocuments {
        /** the allowed clients; empty switches the feature off. Invalid entries are dropped when they are mapped (F-005 AC-2). */
        @Optional
        List<Entry> entries = new ArrayList<>();
        /** how long a stored client document is used after a failed fetch beyond its expiry (F-005 AC-57) */
        @Optional
        Duration staleMaxAge = Duration.ofDays(7);
    }

    /**
     * One allowed client. All members are optional here so that one incomplete entry does not fail the whole configuration; the entry is
     * rejected when it is mapped, the other entries stay (F-005 AC-2).
     */
    @Data
    public static final class Entry {
        /** the exact https url of the client metadata document, which is the client id */
        @Optional
        String clientId;
        /** resource servers (RFC 8707) the client may get tokens for, F-001 rules */
        @Optional
        List<String> resources = new ArrayList<>();
        /** scopes the client may get */
        @Optional
        List<String> scopes = new ArrayList<>();
    }

    @Data
    public static final class Client {

        /**
         * value of {@code clientAuthenticationMethod} marking a public client, i.e. one that cannot keep a
         * secret (browser extension, mobile app, single page app). Such a client is only safe with PKCE.
         */
        public static final String CLIENT_AUTHENTICATION_METHOD_NONE = "none";

        /**
         * value of {@code clientAuthenticationMethod} for a client that signs a jwt with its own key (rfc 7523),
         * see {@link #jwkSetUrl}
         */
        public static final String CLIENT_AUTHENTICATION_METHOD_PRIVATE_KEY_JWT = "private_key_jwt";

        String clientId;
        @Optional
        String clientSecret = "";
        @Optional
        String clientAuthenticationMethod = "client_secret_basic";
        List<String> authorizationGrantTypes;
        /**
         * single redirect uri, kept for configs written before {@link #redirectUris} existed. merged with
         * that list, so both may be set
         */
        @Optional
        String redirectUri = "";
        /**
         * redirect uris matched exactly, as required by rfc 6749. the only exception is a loopback host
         * (127.0.0.0/8, ::1), where the port of the request is ignored per rfc 8252 - spring handles that
         * on its own
         */
        @Optional
        List<String> redirectUris = new ArrayList<>();
        /**
         * redirect uris matched by pattern, for clients whose redirect uri is not known at configuration
         * time. see {@code security.authentication.oauth2.clients.redirectUriPatterns} in
         * edu-sharing.reference.conf for the matching rules and why this is a deliberate relaxation of the
         * exact matching above
         */
        @Optional
        List<String> redirectUriPatterns = new ArrayList<>();
        /**
         * resource servers (absolute http(s) urls, RFC 8707) this client may request access tokens for. With entries the client must send
         * exactly one of them as {@code resource} and its access tokens get that resource as audience; empty keeps the client id as audience.
         * not for connector clients, and never the REST audience of this repository, see F-001
         */
        @Optional
        List<String> resources = new ArrayList<>();
        /**
         * resources (absolute http(s) urls) whose access tokens this confidential client may exchange (RFC 8693) for a short-lived token of
         * the REST API of the same user. Needs the token exchange grant and {@code private_key_jwt} or {@code client_secret_basic}; mutually
         * exclusive with {@link #resources}. See {@code security.authentication.oauth2.clients.exchangeFrom} in edu-sharing.reference.conf
         */
        @Optional
        List<String> exchangeFrom = new ArrayList<>();
        @Optional
        List<String> scopes = new ArrayList<>();
        @Optional
        String accessTokenExpires = "";
        @Optional
        String refreshTokenExpires = "";
        /**
         * the longest life of a refresh token of this client, counted from the authorization; only for a client with the method {@code none}.
         * Without it {@link OAuth2Config#publicClientRefreshTokenMaxAge} counts (F-008 AC-15)
         */
        @Optional
        Duration refreshTokenMaxAge = null;
        @Optional
        boolean requireConsent = false;
        /**
         * whether the client must send a pkce code_challenge (rfc 7636). always on for a public client,
         * see {@link #isPublicClient()} - the code is the only thing protecting the exchange there, and
         * also on for a client using {@link #redirectUriPatterns}.
         */
        @Optional
        boolean requireProofKey = false;
        /**
         * hand a refresh token to this client even though it is public.
         * <p>
         * Spring refuses that by default, so a public client has to run the whole authorization code flow
         * again once its access token expires. Rfc 9700 does allow it as long as the token is rotated,
         * which is switched on together with this flag rather than being a knob of its own - a public
         * client holding a non rotating refresh token is exactly what the rfc rules out.
         * <p>
         * Leave {@link #refreshTokenExpires} empty alongside it, the token then keeps spring's one hour
         * default. Note that with rotation every refresh returns a <em>new</em> refresh token which the
         * client has to store, otherwise it locks itself out after the first one.
         */
        @Optional
        boolean forceRefreshToken = false;
        /**
         * url of the public keys of the client, required for {@code private_key_jwt}: the client proves itself
         * at the token endpoint with a jwt signed by the matching private key
         */
        @Optional
        String jwkSetUrl = "";
        /**
         * jws algorithm the jwt of a {@code private_key_jwt} client is signed with, defaults to ES256
         */
        @Optional
        String tokenEndpointAuthenticationSigningAlgorithm = "";

        /**
         * a client that authenticates with {@code none}, i.e. one that holds no secret
         */
        public boolean isPublicClient() {
            return CLIENT_AUTHENTICATION_METHOD_NONE.equals(clientAuthenticationMethod);
        }

        /**
         * a client that authenticates with a jwt signed by its own key
         */
        public boolean isPrivateKeyJwtClient() {
            return CLIENT_AUTHENTICATION_METHOD_PRIVATE_KEY_JWT.equals(clientAuthenticationMethod);
        }

        /**
         * @return {@link #redirectUri} and {@link #redirectUris} as one set, in configuration order
         */
        public Set<String> getAllRedirectUris() {
            Set<String> all = new LinkedHashSet<>();
            if (!redirectUri.isEmpty()) {
                all.add(redirectUri);
            }
            all.addAll(redirectUris);
            return all;
        }
    }

    @Data
    public static final class TrustedIssuer {
        /**
         * expected iss claim, also the key the token is routed by
         */
        String issuerUri;
        /**
         * explicit jwk set uri, skips openid discovery when set
         */
        @Optional
        String jwkSetUri = "";
        /**
         * expected entry in the aud claim, binds the token to this repository as its target
         */
        @Optional
        String audience = "";
        /**
         * expected azp claim, binds the token to the client it was issued to
         */
        @Optional
        String authorizedParty = "";
        /**
         * claim carrying the edu-sharing user name, defaults to sub
         */
        @Optional
        String usernameClaim = "";
        /**
         * fixed edu-sharing user every token of this issuer is mapped to, takes precedence over usernameClaim
         */
        @Optional
        String username = "";
    }
}
