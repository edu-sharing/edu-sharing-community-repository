package org.edu_sharing.spring.security.server.oauth2.delegated;

import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

import java.util.List;

/**
 * Puts {@code node} and {@code actions} of a delegated authorization (EDUC-5) into its access tokens, at the exchange and at every refresh.
 * Spring chains this after its own customizer, which adds {@code cnf.jkt} from the DPoP proof.
 */
public class DelegatedAccessTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

    @Override
    public void customize(JwtEncodingContext context) {
        OAuth2Authorization authorization = context.getAuthorization();
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType()) || !DelegatedAuthorization.isDelegated(authorization)) {
            return;
        }
        String node = authorization.getAttribute(DelegatedAuthorization.ATTRIBUTE_NODE);
        List<String> actions = authorization.getAttribute(DelegatedAuthorization.ATTRIBUTE_ACTIONS);
        context.getClaims().claim(DelegatedAccessAuthenticator.CLAIM_NODE, node);
        context.getClaims().claim(DelegatedAccessAuthenticator.CLAIM_ACTIONS, actions == null ? List.of() : actions);
    }
}
