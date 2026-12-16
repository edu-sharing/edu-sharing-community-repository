package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

class ResourceBindingTest {

    private static ApplicationInfo home(String clientProtocol, String domain, String clientPort) {
        ApplicationInfo home = Mockito.mock(ApplicationInfo.class, Mockito.CALLS_REAL_METHODS);
        when(home.getProtocol()).thenReturn("http");
        when(home.getHost()).thenReturn("repository-service");
        when(home.getPort()).thenReturn("8080");
        when(home.getClientprotocol()).thenReturn(clientProtocol);
        when(home.getDomain()).thenReturn(domain);
        when(home.getClientport()).thenReturn(clientPort);
        when(home.getWebappname()).thenReturn("edu-sharing");
        return home;
    }

    @Test
    @DisplayName("F-001 AC-18 the rest audience is built from the client base url, not from host and port")
    void restAudienceIsBuiltFromTheClientBaseUrl() {
        // Arrange
        ApplicationInfo home = home("https", "repository.example.org", "443");

        // Act
        String audience = ResourceBinding.restAudience(home);

        // Assert
        assertEquals("https://repository.example.org/edu-sharing/rest", audience);
    }

    @Test
    @DisplayName("F-001 AC-18 the rest audience contains a non-default client port")
    void restAudienceContainsANonDefaultClientPort() {
        // Arrange
        ApplicationInfo home = home("http", "repository.127.0.0.1.nip.io", "8100");

        // Act
        String audience = ResourceBinding.restAudience(home);

        // Assert
        assertEquals("http://repository.127.0.0.1.nip.io:8100/edu-sharing/rest", audience);
    }

    @Test
    @DisplayName("F-001 AC-18 there is no rest audience without a home repository")
    void thereIsNoRestAudienceWithoutAHomeRepository() {
        // Arrange / Act
        String audience = ResourceBinding.restAudience(null);

        // Assert
        assertNull(audience);
    }
}
