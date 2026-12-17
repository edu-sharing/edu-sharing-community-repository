package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.jwk.JWKSet;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.util.List;
import java.util.Set;

/**
 * A client metadata document that passed the validation (F-005 AC-20 to AC-26): what it says about the client. What the client may get
 * (resources, scopes) is not part of it, that comes from the allow-list.
 *
 * @param clientId              the url of the document
 * @param clientName            the {@code client_name} in full, null if the document has none; use {@link #displayName()} for output
 * @param redirectUris          the redirect uris, each an https uri of the host of the client or a loopback uri
 * @param grantTypes            the grant types of the document that this server supports ({@code authorization_code}, {@code refresh_token})
 * @param authenticationMethods {@code none} and/or {@code private_key_jwt}, never empty
 * @param jwks                  the keys: the embedded {@code jwks} or, once fetched, the key set of {@code jwks_uri}; null if there are none
 * @param jwksUri               the {@code jwks_uri} of the document, null if it has none
 */
public record ClientIdMetadataDocument(String clientId, String clientName, List<String> redirectUris, Set<String> grantTypes,
                                       Set<ClientAuthenticationMethod> authenticationMethods, JWKSet jwks, String jwksUri) {

    /** The longest {@code client_name} that is output (AC-23). */
    public static final int MAX_DISPLAY_NAME_LENGTH = 100;

    public boolean allowsPrivateKeyJwt() {
        return authenticationMethods.contains(ClientAuthenticationMethod.PRIVATE_KEY_JWT);
    }

    /** The same document with the keys of its {@code jwks_uri}. */
    public ClientIdMetadataDocument withJwks(JWKSet keys) {
        return new ClientIdMetadataDocument(clientId, clientName, redirectUris, grantTypes, authenticationMethods, keys, jwksUri);
    }

    /** The client name for output: control characters removed, at most 100 characters (AC-23); null if the document has no name. */
    public String displayName() {
        return displayName(clientName);
    }

    public static String displayName(String clientName) {
        if (clientName == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        clientName.codePoints()
                .filter(cp -> !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT
                        && Character.getType(cp) != Character.LINE_SEPARATOR && Character.getType(cp) != Character.PARAGRAPH_SEPARATOR)
                .limit(MAX_DISPLAY_NAME_LENGTH)
                .forEach(out::appendCodePoint);
        return out.toString();
    }
}
