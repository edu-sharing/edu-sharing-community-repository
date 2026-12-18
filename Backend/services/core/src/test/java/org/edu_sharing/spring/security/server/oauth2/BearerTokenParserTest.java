package org.edu_sharing.spring.security.server.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;

class BearerTokenParserTest {

    private static HttpServletRequest requestWith(String queryString, String authorization) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getQueryString()).thenReturn(queryString);
        when(request.getHeader("Authorization")).thenReturn(authorization);
        return request;
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer token-1", "bearer token-1", "BEARER token-1", "bEaReR   token-1"})
    @DisplayName("F-008 AC-7 reads the token of a bearer header with one or more spaces, scheme case-insensitive")
    void readsTheTokenOfAWellFormedBearerHeader(String header) {
        // Arrange

        // Act
        String token = BearerTokenParser.fromHeader(header);
        boolean malformed = BearerTokenParser.isMalformedHeader(header);

        // Assert
        assertEquals("token-1", token);
        assertFalse(malformed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearertoken-1", "Bearer\ttoken-1", "Bearer\ntoken-1", "Bearer ", "Bearer", "Bearer   ", "Bearer a b", "Bearer token-1 ", "Bearer token-1", "bearerx token-1"})
    @DisplayName("F-008 AC-7 a header that starts with bearer and is not of the form is malformed and has no token")
    void aMalformedBearerHeaderHasNoToken(String header) {
        // Arrange

        // Act
        String token = BearerTokenParser.fromHeader(header);
        boolean malformed = BearerTokenParser.isMalformedHeader(header);

        // Assert
        assertNull(token);
        assertTrue(malformed, header);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Basic dXNlcjpwdw==", "DPoP token-1", "EDU-TICKET TICKET_1", "Bear token-1", ""})
    @DisplayName("F-008 AC-7 any other header is no bearer header, malformed or not")
    void anyOtherHeaderIsNoBearerHeader(String header) {
        // Arrange

        // Act
        String token = BearerTokenParser.fromHeader(header);

        // Assert
        assertNull(token);
        assertFalse(BearerTokenParser.isMalformedHeader(header));
        assertFalse(BearerTokenParser.isMalformedHeader(null));
        assertNull(BearerTokenParser.fromHeader(null));
    }

    @Test
    @DisplayName("F-008 AC-5 reads the access token parameter of the query string only, the first occurrence counts")
    void readsTheAccessTokenParameterOfTheQueryStringOnly() {
        // Arrange
        HttpServletRequest formBody = requestWith(null, null);
        when(formBody.getParameter("accessToken")).thenReturn("from-the-body");
        HttpServletRequest twice = requestWith("a=1&accessToken=first&accessToken=second", null);
        HttpServletRequest encoded = requestWith("%61ccessToken=to%6Ben-1&x=y", null);
        HttpServletRequest queryAndBody = requestWith("x=y", null);
        when(queryAndBody.getParameter("accessToken")).thenReturn("from-the-body");
        HttpServletRequest otherName = requestWith("accessTokens=1&xaccessToken=2", null);

        // Act / Assert
        assertNull(BearerTokenParser.fromQuery(formBody));
        assertNull(BearerTokenParser.fromRequest(formBody));
        verify(formBody, never()).getParameter(anyString());
        assertEquals("first", BearerTokenParser.fromQuery(twice));
        assertEquals("token-1", BearerTokenParser.fromQuery(encoded));
        assertNull(BearerTokenParser.fromQuery(queryAndBody));
        assertNull(BearerTokenParser.fromQuery(otherName));
        assertEquals("", BearerTokenParser.fromQuery(requestWith("accessToken=&accessToken=second", null)));
        assertEquals("", BearerTokenParser.fromQuery(requestWith("accessToken", null)));
    }

    @Test
    @DisplayName("F-008 AC-5 the query parameter wins over the bearer header unless it is blank")
    void theQueryParameterWinsOverTheBearerHeaderUnlessItIsBlank() {
        // Arrange
        HttpServletRequest both = requestWith("accessToken=from-query", "Bearer from-header");
        HttpServletRequest blank = requestWith("accessToken=", "Bearer from-header");
        HttpServletRequest headerOnly = requestWith(null, "Bearer from-header");

        // Act / Assert
        assertEquals("from-query", BearerTokenParser.fromRequest(both));
        assertEquals("from-header", BearerTokenParser.fromRequest(blank));
        assertEquals("from-header", BearerTokenParser.fromRequest(headerOnly));
    }
}
