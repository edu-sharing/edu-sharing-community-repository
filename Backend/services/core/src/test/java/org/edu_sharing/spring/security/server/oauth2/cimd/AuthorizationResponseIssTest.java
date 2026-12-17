package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RFC 9207: every redirect of the authorization endpoint carries the issuer, for the clients of the configuration as for the others. */
class AuthorizationResponseIssTest {

    private CimdFlowFixture fixture;
    private AuthorizationEndpointHarness endpoint;

    @BeforeEach
    void setUp() {
        fixture = new CimdFlowFixture();
        endpoint = new AuthorizationEndpointHarness(fixture);
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    /** A request of the static client of the fixture: no consent, no resource. */
    private static Map<String, String> staticRequest() {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("response_type", "code");
        parameters.put("client_id", "static");
        parameters.put("redirect_uri", "https://static.example.org/callback");
        parameters.put("scope", "mcp");
        parameters.put("state", "xyz");
        // Spring 7 asks for PKCE of every client unless it opts out
        parameters.put("code_challenge", CimdFlowFixture.challenge(CimdFlowFixture.VERIFIER));
        parameters.put("code_challenge_method", "S256");
        return parameters;
    }

    @Test
    @DisplayName("F-005 AC-34 a successful authorization response carries iss")
    void aSuccessfulAuthorizationResponseCarriesIss() {
        // Arrange
        AuthorizationEndpointHarness.Result consent = endpoint.get(AuthorizationEndpointHarness.validRequest());
        Map<String, String> approve = new LinkedHashMap<>();
        approve.put("client_id", CimdFlowFixture.CLIENT_ID);
        approve.put("state", consent.redirectParameters().get("state"));
        approve.put("scope", "mcp");

        // Act
        AuthorizationEndpointHarness.Result staticClient = endpoint.get(staticRequest());
        AuthorizationEndpointHarness.Result cimdClient = endpoint.post(approve);

        // Assert
        for (AuthorizationEndpointHarness.Result result : new AuthorizationEndpointHarness.Result[]{staticClient, cimdClient}) {
            Map<String, String> parameters = result.redirectParameters();
            assertNotNull(parameters.get("code"));
            assertEquals("xyz", parameters.get("state"));
            assertEquals(CimdFlowFixture.ISSUER, parameters.get("iss"));
        }
        assertTrue(staticClient.redirect().startsWith("https://static.example.org/callback?"));
        assertTrue(cimdClient.redirect().startsWith(CimdFlowFixture.CALLBACK + "?"));
    }

    @Test
    @DisplayName("F-005 AC-35 a spring error redirect carries iss")
    void aSpringErrorRedirectCarriesIss() {
        // Arrange
        Map<String, String> outsideScope = AuthorizationEndpointHarness.validRequest();
        outsideScope.put("scope", "admin");
        Map<String, String> staticOutsideScope = staticRequest();
        staticOutsideScope.put("scope", "admin");
        Map<String, String> withoutChallenge = AuthorizationEndpointHarness.validRequest();
        withoutChallenge.remove("code_challenge");
        withoutChallenge.remove("code_challenge_method");
        AuthorizationEndpointHarness.Result consent = endpoint.get(AuthorizationEndpointHarness.validRequest());
        Map<String, String> deny = new LinkedHashMap<>();
        deny.put("client_id", CimdFlowFixture.CLIENT_ID);
        deny.put("state", consent.redirectParameters().get("state"));

        // Act
        AuthorizationEndpointHarness.Result invalidScope = endpoint.get(outsideScope);
        AuthorizationEndpointHarness.Result staticInvalidScope = endpoint.get(staticOutsideScope);
        AuthorizationEndpointHarness.Result invalidRequest = endpoint.get(withoutChallenge);
        AuthorizationEndpointHarness.Result denied = endpoint.post(deny);

        // Assert
        assertEquals("invalid_scope", invalidScope.redirectParameters().get("error"));
        assertEquals("invalid_scope", staticInvalidScope.redirectParameters().get("error"));
        assertEquals("invalid_request", invalidRequest.redirectParameters().get("error"));
        assertEquals("access_denied", denied.redirectParameters().get("error"), "a denied consent");
        for (AuthorizationEndpointHarness.Result result : new AuthorizationEndpointHarness.Result[]{invalidScope, staticInvalidScope, invalidRequest, denied}) {
            assertEquals(CimdFlowFixture.ISSUER, result.redirectParameters().get("iss"));
            assertEquals("xyz", result.redirectParameters().get("state"), "the state stays");
        }
    }

    @Test
    @DisplayName("F-005 AC-36 an own error redirect carries iss")
    void anOwnErrorRedirectCarriesIss() {
        // Arrange
        Map<String, String> withoutResource = AuthorizationEndpointHarness.validRequest();
        withoutResource.remove("resource");
        Map<String, String> otherResource = AuthorizationEndpointHarness.validRequest();
        otherResource.put("resource", "https://other.example.org/mcp");
        Map<String, String> staticWithResource = staticRequest();
        staticWithResource.put("resource", "https://other.example.org/mcp");

        // Act
        AuthorizationEndpointHarness.Result missing = endpoint.get(withoutResource);
        AuthorizationEndpointHarness.Result notAllowed = endpoint.get(otherResource);
        AuthorizationEndpointHarness.Result staticNotAllowed = endpoint.get(staticWithResource);

        // Assert
        for (AuthorizationEndpointHarness.Result result : new AuthorizationEndpointHarness.Result[]{missing, notAllowed, staticNotAllowed}) {
            assertEquals("invalid_target", result.redirectParameters().get("error"));
            assertEquals(CimdFlowFixture.ISSUER, result.redirectParameters().get("iss"));
            assertEquals("xyz", result.redirectParameters().get("state"));
        }
    }
}
