package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.edu_sharing.spring.security.server.oauth2.PublicClientRefreshTokenGenerator;
import org.edu_sharing.spring.security.server.oauth2.RedirectUriPatternValidator;
import org.edu_sharing.spring.security.server.oauth2.ResourceBinding;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Maps a valid client metadata document and its allow-list entry to a {@link RegisteredClient} (F-005 AC-6, AC-22, AC-23, AC-24, AC-33).
 * Resources and scopes come from the entry, a {@code scope} or {@code resource} of the document is not even read.
 */
public final class ClientIdMetadataRegisteredClientMapper {

    /** Marks the client as one that comes from a client metadata document. */
    public static final String SETTING_CLIENT_ID_METADATA_DOCUMENT = "settings.client.edu-sharing.client-id-metadata-document";

    /** The {@code client_name} of the document in full, see {@link #clientNameForDisplay}. */
    public static final String SETTING_CLIENT_NAME = "settings.client.edu-sharing.client-name";

    /**
     * The public keys of the client ({@code jwks} or the fetched {@code jwks_uri}) as JSON, for the verification of a {@code private_key_jwt}
     * assertion, see {@link ClientIdMetadataClientAssertionDecoderFactory}. Not set for a client without keys. No {@code jwkSetUrl} is
     * set on purpose: Spring's own decoder factory would fetch it without any of the protections of the safe fetcher.
     */
    public static final String SETTING_JWKS = "settings.client.edu-sharing.jwks";

    private ClientIdMetadataRegisteredClientMapper() {
    }

    /** AC-6: base64url without padding of the SHA-256 of the client id, 43 characters, the same on every node and after every restart. */
    public static String idOf(String clientId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(clientId.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static RegisteredClient toRegisteredClient(ClientIdMetadataConfig.AllowedClient entry, ClientIdMetadataDocument document) {
        RegisteredClient.Builder builder = RegisteredClient.withId(idOf(entry.clientId()))
                .clientId(entry.clientId());
        document.authenticationMethods().forEach(builder::clientAuthenticationMethod);
        document.grantTypes().forEach(grantType -> builder.authorizationGrantType(new AuthorizationGrantType(grantType)));
        entry.scopes().forEach(builder::scope);

        List<String> patterns = new ArrayList<>();
        for (String redirectUri : document.redirectUris()) {
            builder.redirectUri(redirectUri);
            // AC-22: a loopback redirect uri matches with any port
            String pattern = RedirectUriPatternValidator.loopbackAnyPortPattern(redirectUri);
            if (pattern != null && !patterns.contains(pattern)) {
                patterns.add(pattern);
            }
        }

        ClientSettings.Builder settings = ClientSettings.builder()
                .requireProofKey(true)
                // AC-33: the client was vetted by the list of the operator, not by the user
                .requireAuthorizationConsent(true)
                .setting(SETTING_CLIENT_ID_METADATA_DOCUMENT, true)
                .setting(ResourceBinding.SETTING_RESOURCES, List.copyOf(entry.resources()));
        if (!patterns.isEmpty()) {
            settings.setting(RedirectUriPatternValidator.SETTING_REDIRECT_URI_PATTERNS, List.copyOf(patterns));
        }
        if (document.allowsPrivateKeyJwt()) {
            // Spring reports a client assertion as client_secret_jwt unless the client has a signature algorithm; the algorithms that are
            // accepted are chosen by the decoder from the keys of the client, not by this setting
            settings.tokenEndpointAuthenticationSigningAlgorithm(SignatureAlgorithm.RS256);
            if (document.jwks() != null) {
                settings.setting(SETTING_JWKS, document.jwks().toString());
            }
        }
        if (document.clientName() != null) {
            settings.setting(SETTING_CLIENT_NAME, document.clientName());
        }
        TokenSettings.Builder tokenSettings = TokenSettings.builder();
        if (document.grantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN.getValue())) {
            // Spring hands a public client no refresh token unless asked to, and a refresh token of a public client is rotated (F-005 AC-49)
            settings.setting(PublicClientRefreshTokenGenerator.SETTING_FORCE_REFRESH_TOKEN, true);
            tokenSettings.reuseRefreshTokens(false);
        }
        builder.clientSettings(settings.build());
        builder.tokenSettings(tokenSettings.build());
        return builder.build();
    }

    /** Whether the client comes from a client metadata document. */
    public static boolean isClientIdMetadataClient(RegisteredClient client) {
        return client != null && Boolean.TRUE.equals(client.getClientSettings().getSetting(SETTING_CLIENT_ID_METADATA_DOCUMENT));
    }

    /** The {@code client_name} in full, null if the client has none. */
    public static String clientName(RegisteredClient client) {
        return client == null ? null : client.getClientSettings().getSetting(SETTING_CLIENT_NAME);
    }

    /** The client name for output (AC-23): control characters removed, at most 100 characters; null if the client has none. */
    public static String clientNameForDisplay(RegisteredClient client) {
        return ClientIdMetadataDocument.displayName(clientName(client));
    }
}
