package org.edu_sharing.restservices.login.v1.model;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OAuth2ConsentTest {

    @Test
    void splitsOneSpaceDelimitedValue() {
        // Arrange
        List<String> raw = Collections.singletonList("mcp:read mcp:write");

        // Act
        List<String> result = OAuth2Consent.splitScopes(raw);

        // Assert
        assertEquals(Arrays.asList("mcp:read", "mcp:write"), result);
    }

    @Test
    void acceptsRepeatedParametersAndDeduplicatesKeepingOrder() {
        // Arrange
        List<String> raw = Arrays.asList("mcp:write", "mcp:read  mcp:write", " ", null, "openid\tmcp:read");

        // Act
        List<String> result = OAuth2Consent.splitScopes(raw);

        // Assert
        assertEquals(Arrays.asList("mcp:write", "mcp:read", "openid"), result);
    }

    @Test
    void handlesNullAndEmptyInput() {
        // Arrange / Act / Assert
        assertEquals(Collections.emptyList(), OAuth2Consent.splitScopes(null));
        assertEquals(Collections.emptyList(), OAuth2Consent.splitScopes(Collections.singletonList("")));
    }
}
