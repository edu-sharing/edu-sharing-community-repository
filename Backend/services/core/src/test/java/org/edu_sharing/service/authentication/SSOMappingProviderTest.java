package org.edu_sharing.service.authentication;

import com.typesafe.config.ConfigFactory;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.service.authentication.authByApp.config.AuthByAppConfigProvider;
import org.edu_sharing.service.authentication.sso.config.ExternalConfigProvider;
import org.edu_sharing.service.authentication.sso.mapping.Mapping;
import org.edu_sharing.service.lti13.sso.config.LTIConfigProvider;
import org.edu_sharing.spring.security.oauth2.config.OAuth2ConfigProvider;
import org.edu_sharing.spring.security.saml2.config.Saml2ConfigProvider;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SSOMappingProviderTest {

    private SSOMappingProvider provider() {
        LightbendConfigLoader configLoader = mock(LightbendConfigLoader.class);
        when(configLoader.getConfig()).thenReturn(ConfigFactory.parseString(
                "security.sso.settings { createUser = false, updateUser = true, createGroups = true, hashUserName = false, hashGroupNames = false, updateMemberships = true, debug = false, setupHomeDir = true, organisationParam = \"org\", globalGroupsParam = \"groups\" }"));
        return new SSOMappingProvider(
                mock(OAuth2ConfigProvider.class),
                mock(Saml2ConfigProvider.class),
                mock(LTIConfigProvider.class),
                mock(ExternalConfigProvider.class),
                mock(AuthByAppConfigProvider.class),
                configLoader);
    }

    @Test
    void returnsDefaultMappingWhenNoSsoTypeIsSet() {
        // Arrange
        SSOMappingProvider provider = provider();

        // Act
        Mapping mapping = provider.getMapping(Collections.emptyMap());

        // Assert
        assertNotNull(mapping);
        assertFalse(mapping.getSettings().isCreateUser());
        assertTrue(mapping.getPerson().isEmpty());
    }

    @Test
    void stillRejectsUnknownSsoType() {
        // Arrange
        SSOMappingProvider provider = provider();
        Map<String, String> attributes = Map.of(SSOAuthorityMapper.PARAM_SSO_TYPE, "unknown");

        // Act / Assert
        assertThrows(IllegalStateException.class, () -> provider.getMapping(attributes));
    }
}
