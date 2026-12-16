package org.edu_sharing.service.toolpermission;

import org.edu_sharing.alfresco.service.connector.ConnectorList;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.connector.ConnectorServiceFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolPermissionServiceMcpTest {

	@Test
	@DisplayName("F-002 AC-30 the mcp tool permissions are predefined and not granted to everyone")
	void mcpToolPermissionsArePredefinedAndNotGrantedToEveryone() {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class, Mockito.CALLS_REAL_METHODS);
		ConnectorList connectors = new ConnectorList();
		connectors.setConnectors(new ArrayList<>());

		// Act
		List<String> predefined;
		List<String> grantedToEveryone;
		try (MockedStatic<ConnectorServiceFactory> factory = Mockito.mockStatic(ConnectorServiceFactory.class)) {
			factory.when(() -> ConnectorServiceFactory.getConnectorList(tps)).thenReturn(connectors);
			predefined = tps.getAllPredefinedToolPermissions();
			grantedToEveryone = tps.getAllDefaultAllowedToolpermissions();
		}

		// Assert
		assertTrue(predefined.contains(CCConstants.CCM_VALUE_TOOLPERMISSION_MCP));
		assertTrue(predefined.contains(CCConstants.CCM_VALUE_TOOLPERMISSION_MCP_WRITE));
		assertFalse(grantedToEveryone.contains(CCConstants.CCM_VALUE_TOOLPERMISSION_MCP));
		assertFalse(grantedToEveryone.contains(CCConstants.CCM_VALUE_TOOLPERMISSION_MCP_WRITE));
		assertTrue(grantedToEveryone.contains(CCConstants.CCM_VALUE_TOOLPERMISSION_INVITE),
				"the default list itself is not empty");
	}
}
