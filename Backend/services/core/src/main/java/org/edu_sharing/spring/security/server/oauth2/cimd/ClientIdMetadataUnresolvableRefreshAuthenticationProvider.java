package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.edu_sharing.spring.security.server.oauth2.ClientSources;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.util.Assert;

/**
 * The refresh of a client of the allow-list that cannot be resolved (F-005 AC-52), sent by that client itself without client authentication:
 * answered with {@code invalid_grant}, so that the assistant starts a new authorization, and not with {@code invalid_client}.
 * <p>
 * Has to be the <em>last</em> client authentication provider. The {@code ProviderManager} goes on after an {@link AuthenticationException}
 * and keeps the last one, so every provider in front of this one has failed the request with {@code invalid_client} (or ignored it) and this
 * one replaces that error. For every other request it returns {@code null} and leaves the error as it is: an unlisted client id and a static
 * client stay {@code invalid_client}, a resolvable client never gets here because it was authenticated in front.
 * <p>
 * Whether the client id is listed is asked of the list, nothing is fetched. A client removed from the list (AC-42) is not listed any more
 * and stays {@code invalid_client}.
 */
public final class ClientIdMetadataUnresolvableRefreshAuthenticationProvider implements AuthenticationProvider {

    private static final String ERROR_URI = "https://datatracker.ietf.org/doc/html/rfc6749#section-5.2";

    private final ClientSources clientSources;

    public ClientIdMetadataUnresolvableRefreshAuthenticationProvider(ClientSources clientSources) {
        Assert.notNull(clientSources, "clientSources cannot be null");
        this.clientSources = clientSources;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2ClientAuthenticationToken clientAuthentication = (OAuth2ClientAuthenticationToken) authentication;
        if (!ClientAuthenticationMethod.NONE.equals(clientAuthentication.getClientAuthenticationMethod())
                || !AuthorizationGrantType.REFRESH_TOKEN.getValue()
                        .equals(clientAuthentication.getAdditionalParameters().get(OAuth2ParameterNames.GRANT_TYPE))) {
            return null;
        }
        String clientId = clientAuthentication.getPrincipal().toString();
        ClientIdMetadataRegisteredClientRepository documents = clientSources.clientIdMetadataClients();
        // a static client with this id is not ours to judge (the static clients come first, AC-8)
        if (documents == null || !documents.isListed(clientId) || clientSources.staticClients().findByClientId(clientId) != null) {
            return null;
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT,
                "The client of this authorization cannot be resolved", ERROR_URI));
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2ClientAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
