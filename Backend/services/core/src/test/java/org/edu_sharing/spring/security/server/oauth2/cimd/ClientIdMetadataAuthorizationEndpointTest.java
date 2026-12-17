package org.edu_sharing.spring.security.server.oauth2.cimd;

import ch.qos.logback.classic.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The authorization endpoint for the clients of client id metadata documents. */
class ClientIdMetadataAuthorizationEndpointTest {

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

    private static Map<String, String> without(Map<String, String> request, String... names) {
        Map<String, String> copy = new LinkedHashMap<>(request);
        for (String name : names) {
            copy.remove(name);
        }
        return copy;
    }

    private static Map<String, String> with(Map<String, String> request, String name, String value) {
        Map<String, String> copy = new LinkedHashMap<>(request);
        copy.put(name, value);
        return copy;
    }

    private static void assertErrorPage(AuthorizationEndpointHarness.Result result) {
        assertNull(result.redirect(), "never redirected");
        assertEquals(400, result.status());
        assertTrue(result.contentType().startsWith("text/html"));
        assertTrue(result.body().contains("<html"), "an HTML page");
    }

    @Test
    @DisplayName("F-005 AC-27 answers an unresolvable client with an error page and no redirect")
    void answersAnUnresolvableClientWithAnErrorPageAndNoRedirect() {
        // Arrange
        AuthorizationEndpointHarness.Result resolvable = endpoint.get(AuthorizationEndpointHarness.validRequest());
        fixture.document.set(Optional.empty());

        // Act
        AuthorizationEndpointHarness.Result result = endpoint.get(AuthorizationEndpointHarness.validRequest());

        // Assert
        assertNotNull(resolvable.redirect(), "the same request of a resolvable client is redirected (to the consent page)");
        assertErrorPage(result);
        assertFalse(result.passedOn());
    }

    @Test
    @DisplayName("F-005 AC-28 a redirect uri that does not match the document gets the error page")
    void aRedirectUriThatDoesNotMatchTheDocumentGetsTheErrorPage() {
        // Arrange
        Map<String, String> otherHost = with(AuthorizationEndpointHarness.validRequest(), "redirect_uri", "https://evil.example.org/callback");
        Map<String, String> otherPath = with(AuthorizationEndpointHarness.validRequest(), "redirect_uri", CimdFlowFixture.CALLBACK + "/other");
        Map<String, String> loopback = with(AuthorizationEndpointHarness.validRequest(), "redirect_uri", "http://127.0.0.1:8765/callback");

        // Act
        AuthorizationEndpointHarness.Result host = endpoint.get(otherHost);
        AuthorizationEndpointHarness.Result path = endpoint.get(otherPath);
        AuthorizationEndpointHarness.Result notInDocument = endpoint.get(loopback);

        // Assert
        assertErrorPage(host);
        assertErrorPage(path);
        assertErrorPage(notInDocument);
    }

    @Test
    @DisplayName("F-005 AC-29 requires pkce S256")
    void requiresPkceS256() {
        // Arrange
        Map<String, String> noChallenge = without(AuthorizationEndpointHarness.validRequest(), "code_challenge", "code_challenge_method");
        Map<String, String> plain = with(AuthorizationEndpointHarness.validRequest(), "code_challenge_method", "plain");

        // Act
        AuthorizationEndpointHarness.Result missing = endpoint.get(noChallenge);
        AuthorizationEndpointHarness.Result notS256 = endpoint.get(plain);

        // Assert
        assertEquals("invalid_request", missing.redirectParameters().get("error"));
        assertTrue(missing.redirect().startsWith(CimdFlowFixture.CALLBACK + "?"));
        assertEquals("invalid_request", notS256.redirectParameters().get("error"));
    }

    @Test
    @DisplayName("F-005 AC-30 requires a resource of the entry and answers invalid_target")
    void requiresAResourceOfTheEntryAndAnswersInvalidTarget() {
        // Arrange
        Map<String, String> none = without(AuthorizationEndpointHarness.validRequest(), "resource");
        Map<String, String> other = with(AuthorizationEndpointHarness.validRequest(), "resource", "https://other.example.org/mcp");

        // Act
        AuthorizationEndpointHarness.Result missing = endpoint.get(none);
        AuthorizationEndpointHarness.Result notOfTheEntry = endpoint.get(other);
        AuthorizationEndpointHarness.Result valid = endpoint.get(AuthorizationEndpointHarness.validRequest());

        // Assert
        assertEquals("invalid_target", missing.redirectParameters().get("error"));
        assertEquals("invalid_target", notOfTheEntry.redirectParameters().get("error"));
        assertFalse(valid.redirectParameters().containsKey("error"));
    }

    @Test
    @DisplayName("F-005 AC-31 an unlisted and an unresolvable client get the same error page")
    void anUnlistedAndAnUnresolvableClientGetTheSameErrorPage() {
        // Arrange
        Map<String, String> unlisted = with(AuthorizationEndpointHarness.validRequest(), "client_id", "https://unlisted.example.org/client.json");
        fixture.document.set(Optional.empty());

        // Act
        AuthorizationEndpointHarness.Result notOnTheList = endpoint.get(unlisted);
        AuthorizationEndpointHarness.Result cannotBeResolved = endpoint.get(AuthorizationEndpointHarness.validRequest());

        // Assert
        assertErrorPage(notOnTheList);
        assertErrorPage(cannotBeResolved);
        assertEquals(notOnTheList.status(), cannotBeResolved.status());
        assertEquals(notOnTheList.contentType(), cannotBeResolved.contentType());
        assertEquals(notOnTheList.body(), cannotBeResolved.body(), "the page does not say which of the two applies");
    }

    @Test
    @DisplayName("F-005 AC-32 defaults to the scopes of the entry and refuses scopes outside it")
    void defaultsToTheScopesOfTheEntryAndRefusesScopesOutsideIt() {
        // Arrange
        Map<String, String> noScope = without(AuthorizationEndpointHarness.validRequest(), "scope");
        Map<String, String> outside = with(AuthorizationEndpointHarness.validRequest(), "scope", "mcp admin");

        // Act
        AuthorizationEndpointHarness.Result defaulted = endpoint.get(noScope);
        AuthorizationEndpointHarness.Result refused = endpoint.get(outside);

        // Assert
        assertTrue(defaulted.redirect().contains("/rest/authentication/v1/oauth2consent"), "processed: the user is sent to the consent page");
        assertEquals("mcp", defaulted.redirectParameters().get("scope"), "with the scopes of the entry");
        assertEquals("invalid_scope", refused.redirectParameters().get("error"));
    }

    @Test
    @DisplayName("F-005 AC-58 logs an unlisted https client id once a minute")
    void logsAnUnlistedHttpsClientIdOnceAMinute() {
        // Arrange
        String unlisted = "https://unlisted.example.org/client.json";
        Map<String, String> request = with(AuthorizationEndpointHarness.validRequest(), "client_id", unlisted);
        Map<String, String> otherClient = with(AuthorizationEndpointHarness.validRequest(), "client_id", "https://other.example.org/client.json");
        Map<String, String> plainClient = with(AuthorizationEndpointHarness.validRequest(), "client_id", "unknown-static-client");

        try (LogCapture log = new LogCapture(ClientIdMetadataAuthorizationRequestConverter.class)) {
            // Act
            endpoint.get(request);
            endpoint.get(request);
            int afterTwo = log.messages(Level.INFO).size();
            endpoint.get(otherClient);
            endpoint.get(plainClient);
            int afterOther = log.messages(Level.INFO).size();
            fixture.offset.set(Duration.ofSeconds(61));
            endpoint.get(request);

            // Assert
            assertEquals(1, afterTwo, "once for the client id");
            assertTrue(log.messages(Level.INFO).get(0).contains(unlisted));
            assertEquals(2, afterOther, "the other client id is logged, a client id that is no https url is not");
            assertEquals(3, log.messages(Level.INFO).size(), "after a minute it is logged again");
            Mockito.verify(fixture.store, Mockito.never()).resolve(unlisted);
        }
    }
}
