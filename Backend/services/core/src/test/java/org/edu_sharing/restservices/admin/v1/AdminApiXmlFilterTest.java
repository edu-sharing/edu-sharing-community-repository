package org.edu_sharing.restservices.admin.v1;

import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminApiXmlFilterTest {

    @Test
    void homeApplicationFilterHidesAllSecrets() {
        // Arrange
        String xml = CCConstants.REPOSITORY_FILE_HOME;

        // Act
        List<String> filter = Arrays.asList(AdminApi.XML_FILTER.get(xml));

        // Assert
        assertTrue(filter.contains(ApplicationInfo.KEY_PRIVATE_KEY));
        assertTrue(filter.contains(ApplicationInfo.KEY_OAUTH2_PRIVATE_KEY));
        assertTrue(filter.contains("password"));
    }
}
