package org.edu_sharing.spring.security.server.oauth2;

import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OAuth2AuthorizationServerConfigTest {

    private static OAuth2Config.Client client(String id) {
        OAuth2Config.Client client = new OAuth2Config.Client();
        client.setClientId(id);
        client.setClientSecret("{noop}secret-of-" + id);
        client.setAuthorizationGrantTypes(List.of("authorization_code"));
        client.setRedirectUri("https://client.example.org/callback");
        return client;
    }

    @Test
    @DisplayName("F-002 AC-41 warns about an exchangeFrom entry that is no resource of a client and still registers the client")
    void warnsAboutAnExchangeFromEntryThatIsNoResourceOfAClientAndStillRegistersTheClient() {
        // Arrange
        OAuth2Config.Client holder = client("holder");
        holder.setResources(List.of("https://mcp.example.org/mcp"));
        OAuth2Config.Client exchanger = client("exchanger");
        exchanger.setAuthorizationGrantTypes(List.of("urn:ietf:params:oauth:grant-type:token-exchange"));
        exchanger.setExchangeFrom(List.of("https://mcp.example.org/mcp", "https://mistyped.example.org/mcp"));
        OAuth2Config config = new OAuth2Config();
        config.setClients(List.of(holder, exchanger));
        OAuth2ConfigService configService = Mockito.mock(OAuth2ConfigService.class);
        Mockito.when(configService.getDefaultConfig()).thenReturn(config);
        ApplicationInfo home = Mockito.mock(ApplicationInfo.class);
        Mockito.when(home.getBaseUrl()).thenReturn("http://repository-service:8080");
        Mockito.when(home.getClientBaseUrl()).thenReturn("https://repo.example.org/edu-sharing");
        OAuth2AuthorizationServerConfig underTest = new OAuth2AuthorizationServerConfig();
        underTest.oAuth2ConfigService = configService;

        // Act
        RegisteredClientRepository repository;
        List<String> warnings;
        try (MockedStatic<ApplicationInfoList> infos = Mockito.mockStatic(ApplicationInfoList.class)) {
            infos.when(ApplicationInfoList::getHomeRepository).thenReturn(home);
            repository = underTest.registeredClientRepository();
            warnings = OAuth2AuthorizationServerConfig.warnAboutUnknownExchangeResources(List.of(
                    repository.findByClientId("holder"), repository.findByClientId("exchanger")));
        }

        // Assert
        RegisteredClient registered = repository.findByClientId("exchanger");
        assertNotNull(registered);
        assertEquals(List.of("https://mcp.example.org/mcp", "https://mistyped.example.org/mcp"), ResourceBinding.exchangeFrom(registered));
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("https://mistyped.example.org/mcp"));
        assertTrue(warnings.get(0).contains("exchanger"));
    }
}
