package org.edu_sharing.spring.security.server.oauth2.persistence;

import org.edu_sharing.spring.security.server.oauth2.delegated.DelegatedAuthorization;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * The attributes of a delegated authorization are stored as JSON in oauth2_authorization and have to come back with the types the token exchange
 * and the refresh read them as.
 */
class DelegatedAuthorizationPersistenceTest {

    @Test
    void theAttributesOfADelegatedAuthorizationSurviveARoundTrip() {
        // Arrange
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put(java.security.Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated("alice", null, List.of()));
        attributes.put(DelegatedAuthorization.ATTRIBUTE_NODE, "node-1");
        attributes.put(DelegatedAuthorization.ATTRIBUTE_ACTIONS, new ArrayList<>(List.of("read", "write")));
        attributes.put(DelegatedAuthorization.ATTRIBUTE_JKT, "thumbprint");
        attributes.put(DelegatedAuthorization.ATTRIBUTE_FIRST_ISSUED_AT, "1800000000");
        JsonMapper jsonMapper = AlfrescoOAuth2AuthorizationService.createJsonMapper();

        // Act
        String json = jsonMapper.writeValueAsString(attributes);
        Map<String, Object> restored = jsonMapper.readValue(json, jsonMapper.getTypeFactory().constructMapType(Map.class, String.class, Object.class));

        // Assert
        UsernamePasswordAuthenticationToken principal = assertInstanceOf(UsernamePasswordAuthenticationToken.class,
                restored.get(java.security.Principal.class.getName()));
        assertEquals("alice", principal.getName());
        assertEquals("node-1", restored.get(DelegatedAuthorization.ATTRIBUTE_NODE));
        assertEquals(List.of("read", "write"), restored.get(DelegatedAuthorization.ATTRIBUTE_ACTIONS));
        assertEquals("thumbprint", restored.get(DelegatedAuthorization.ATTRIBUTE_JKT));
        assertEquals("1800000000", restored.get(DelegatedAuthorization.ATTRIBUTE_FIRST_ISSUED_AT));
    }
}
