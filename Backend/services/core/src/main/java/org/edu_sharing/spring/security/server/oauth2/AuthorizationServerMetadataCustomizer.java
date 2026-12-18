package org.edu_sharing.spring.security.server.oauth2;

import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadata;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * What the repository adds to the authorization server metadata of Spring (F-003, F-005): {@code authorization_response_iss_parameter_supported}
 * (RFC 9207, always: every authorization response carries {@code iss}, AC-37) and, only while the allow-list of Client ID Metadata Documents is
 * not empty, {@code client_id_metadata_document_supported} and {@code none} as token endpoint authentication method (AC-3, AC-56); {@code none} is also announced while a static public client is
 * configured (F-008 AC-38). The other
 * metadata is unchanged.
 */
public final class AuthorizationServerMetadataCustomizer implements Consumer<OAuth2AuthorizationServerMetadata.Builder> {

    public static final String AUTHORIZATION_RESPONSE_ISS_PARAMETER_SUPPORTED = "authorization_response_iss_parameter_supported";
    public static final String CLIENT_ID_METADATA_DOCUMENT_SUPPORTED = "client_id_metadata_document_supported";

    private final BooleanSupplier clientIdMetadataDocumentsEnabled;
    private final BooleanSupplier staticPublicClientConfigured;

    /** @param clientIdMetadataDocumentsEnabled asked for on every request, so that a refreshed configuration counts */
    public AuthorizationServerMetadataCustomizer(BooleanSupplier clientIdMetadataDocumentsEnabled) {
        this(clientIdMetadataDocumentsEnabled, () -> false);
    }

    /**
     * @param clientIdMetadataDocumentsEnabled asked for on every request, so that a refreshed configuration counts
     * @param staticPublicClientConfigured     whether a static client authenticates with {@code none}; {@code none} is announced for it as well
     *                                         (F-008 AC-38), the CIMD flag stays bound to the list
     */
    public AuthorizationServerMetadataCustomizer(BooleanSupplier clientIdMetadataDocumentsEnabled, BooleanSupplier staticPublicClientConfigured) {
        this.clientIdMetadataDocumentsEnabled = clientIdMetadataDocumentsEnabled;
        this.staticPublicClientConfigured = staticPublicClientConfigured;
    }

    @Override
    public void accept(OAuth2AuthorizationServerMetadata.Builder metadata) {
        metadata.claim(AUTHORIZATION_RESPONSE_ISS_PARAMETER_SUPPORTED, true);
        boolean documents = clientIdMetadataDocumentsEnabled.getAsBoolean();
        if (documents) {
            metadata.claim(CLIENT_ID_METADATA_DOCUMENT_SUPPORTED, true);
        }
        if (documents || staticPublicClientConfigured.getAsBoolean()) {
            metadata.tokenEndpointAuthenticationMethods(methods -> {
                if (!methods.contains(ClientAuthenticationMethod.NONE.getValue())) {
                    methods.add(ClientAuthenticationMethod.NONE.getValue());
                }
            });
        }
    }
}
