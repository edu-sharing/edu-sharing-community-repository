package org.edu_sharing.service.toolpermission;

import org.edu_sharing.alfresco.service.connector.Connector;
import org.edu_sharing.alfresco.service.connector.ConnectorList;
import org.edu_sharing.service.connector.ConnectorServiceFactory;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolPermissionServiceConnectorTest {

	@Test
	void addConnectorToolpermissionsIncludesToolsFromConnector2() {
		// Arrange
		Connector tinymce = new Connector();
		tinymce.setId("TINYMCE");
		ConnectorList list = new ConnectorList();
		list.setConnectors(List.of(tinymce));
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class, Mockito.CALLS_REAL_METHODS);
		List<String> toInit = new ArrayList<>();

		// Act
		try (MockedStatic<ConnectorServiceFactory> factory = Mockito.mockStatic(ConnectorServiceFactory.class)) {
			factory.when(() -> ConnectorServiceFactory.getConnectorList(tps)).thenReturn(list);
			tps.addConnectorToolpermissions(toInit);
		}

		// Assert
		assertTrue(toInit.contains("TOOLPERMISSION_CONNECTOR_TINYMCE"));
		assertTrue(toInit.contains("TOOLPERMISSION_CONNECTOR_TINYMCE_safe"));
	}
}
