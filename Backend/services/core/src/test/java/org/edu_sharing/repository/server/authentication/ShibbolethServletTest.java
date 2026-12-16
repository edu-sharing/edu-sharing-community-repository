package org.edu_sharing.repository.server.authentication;

import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.authentication.SSOAuthorityMapper;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The servlet needs the full spring wiring, so only the extracted decision is tested.
 */
class ShibbolethServletTest {

    private static Map<String, String> session() {
        return Map.of(CCConstants.AUTH_USERNAME, "someone");
    }

    @Test
    void validSessionWithoutSsoAttributesJustRedirects() {
        // Arrange
        Map<String, String> ssoMap = new HashMap<>();

        // Act
        boolean result = ShibbolethServlet.isLocalSessionWithoutSso(session(), ssoMap);

        // Assert
        assertTrue(result);
    }

    @Test
    void validSessionWithSsoAttributesIsProcessed() {
        // Arrange
        Map<String, String> ssoMap = Map.of(SSOAuthorityMapper.PARAM_SSO_TYPE, SSOAuthorityMapper.SSO_TYPE_SAML2);

        // Act
        boolean result = ShibbolethServlet.isLocalSessionWithoutSso(session(), ssoMap);

        // Assert
        assertFalse(result);
    }

    @Test
    void withoutSessionTheSsoFlowRuns() {
        // Arrange / Act
        boolean result = ShibbolethServlet.isLocalSessionWithoutSso(null, Collections.emptyMap());

        // Assert
        assertFalse(result);
    }
}
