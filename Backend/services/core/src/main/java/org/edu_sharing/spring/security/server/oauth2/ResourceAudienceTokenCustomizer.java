package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAccessTokenCustomizer;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

import java.util.List;
import java.util.Map;

/**
 * The one customizer of the claims of an access token (Spring takes a single bean): {@code node} and {@code actions} of a delegated
 * authorization ({@link DelegatedAccessTokenCustomizer}) and the audience of an authorization with a granted resource (F-001).
 * <p>
 * With a granted resource the {@code aud} is that resource only, at the code exchange and at every refresh. Without one Spring's {@code aud}
 * (the client id) stays, so connector tokens and the tokens of clients without {@code resources} do not change.
 * <p>
 * The token of a resource token exchange (F-002) has the REST audience only, {@code azp} and {@code act}.
 */
public class ResourceAudienceTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

    private final OAuth2TokenCustomizer<JwtEncodingContext> delegated = new DelegatedAccessTokenCustomizer();

    @Override
    public void customize(JwtEncodingContext context) {
        delegated.customize(context);
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
            return;
        }
        OAuth2Authorization authorization = context.getAuthorization();
        String exchangeAudience = authorization == null ? null : authorization.getAttribute(ResourceTokenExchangeAuthenticationProvider.ATTRIBUTE_AUDIENCE);
        if (exchangeAudience != null) {
            // F-002: the token of an exchange is for the REST API only, issued to the client that exchanged, on behalf of the user (sub)
            String clientId = context.getRegisteredClient().getClientId();
            context.getClaims().audience(List.of(exchangeAudience))
                    .claim("azp", clientId)
                    .claim("act", Map.of("sub", clientId));
            return;
        }
        String resource = ResourceBinding.grantedResource(authorization);
        if (resource != null) {
            context.getClaims().audience(List.of(resource));
        }
    }
}
