package org.edu_sharing.service.connector;

import org.edu_sharing.alfresco.service.connector.Connector;
import org.edu_sharing.alfresco.service.connector.ConnectorList;
import org.edu_sharing.alfresco.service.connector.ConnectorService;
import org.edu_sharing.service.toolpermission.ToolPermissionService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ConnectorServiceFactoryTest {

	private static Connector connector(String id) {
		Connector c = new Connector();
		c.setId(id);
		return c;
	}

	private static ConnectorService serviceReturning(List<Connector> connectors, boolean fromConnector2) {
		ConnectorList list = new ConnectorList();
		list.setConnectors(connectors);
		list.setSimpleConnectors(new ArrayList<>());
		ConnectorService service = Mockito.mock(ConnectorService.class);
		Mockito.when(service.resolve()).thenReturn(new ConnectorService.Resolved(list, fromConnector2));
		return service;
	}

	@Test
	void connector2ToolIsEnsuredOnceAndFilteredByToolpermission() throws Throwable {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class);
		Mockito.when(tps.hasToolPermissionForConnector("TINYMCE")).thenReturn(true);
		List<Connector> connectors = new ArrayList<>();
		ConnectorService service = serviceReturning(connectors, true);
		Set<String> ensured = new HashSet<>();

		// Act
		ConnectorServiceFactory.getConnectorList(tps, service, () -> false, ensured);
		connectors.add(connector("TINYMCE"));
		ConnectorList second = ConnectorServiceFactory.getConnectorList(tps, service, () -> false, ensured);
		ConnectorServiceFactory.getConnectorList(tps, service, () -> false, ensured);

		// Assert
		Mockito.verify(tps, Mockito.times(1)).ensureConnectorToolpermissions(Mockito.anyCollection());
		Mockito.verify(tps).ensureConnectorToolpermissions(List.of("TINYMCE"));
		Mockito.verify(tps, Mockito.atLeastOnce()).hasToolPermissionForConnector("TINYMCE");
		assertEquals(1, second.getConnectors().size());
	}

	@Test
	void adminPathAlsoEnsuresAndSkipsTheFilter() throws Throwable {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class);
		ConnectorService service = serviceReturning(List.of(connector("TINYMCE")), true);

		// Act
		ConnectorList list = ConnectorServiceFactory.getConnectorList(tps, service, () -> true, new HashSet<>());

		// Assert
		Mockito.verify(tps).ensureConnectorToolpermissions(List.of("TINYMCE"));
		Mockito.verify(tps, Mockito.never()).hasToolPermissionForConnector(Mockito.anyString());
		assertEquals(1, list.getConnectors().size());
	}

	@Test
	void failedEnsureDoesNotBreakTheListAndIsRetried() throws Throwable {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class);
		Mockito.doThrow(new RuntimeException("boom")).doNothing().when(tps).ensureConnectorToolpermissions(Mockito.anyCollection());
		ConnectorService service = serviceReturning(List.of(connector("TINYMCE")), true);
		Set<String> ensured = new HashSet<>();

		// Act
		ConnectorList first = ConnectorServiceFactory.getConnectorList(tps, service, () -> true, ensured);
		boolean ensuredAfterFailure = ensured.contains("TINYMCE");
		ConnectorServiceFactory.getConnectorList(tps, service, () -> true, ensured);

		// Assert
		assertEquals(1, first.getConnectors().size());
		assertFalse(ensuredAfterFailure);
		assertTrue(ensured.contains("TINYMCE"));
		Mockito.verify(tps, Mockito.times(2)).ensureConnectorToolpermissions(Mockito.anyCollection());
	}

	@Test
	void configuredConnectorsAreNotEnsured() throws Throwable {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class);
		ConnectorService service = serviceReturning(List.of(connector("TINYMCE")), false);

		// Act
		ConnectorServiceFactory.getConnectorList(tps, service, () -> true, new HashSet<>());

		// Assert
		Mockito.verify(tps, Mockito.never()).ensureConnectorToolpermissions(Mockito.anyCollection());
	}

	@Test
	void reentrantCallDuringEnsureDoesNotEnsureAgain() throws Throwable {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class);
		ConnectorService service = serviceReturning(List.of(connector("TINYMCE")), true);
		Set<String> ensured = new HashSet<>();
		Mockito.doAnswer(invocation -> {
			ConnectorServiceFactory.getConnectorList(tps, service, () -> true, ensured);
			return null;
		}).when(tps).ensureConnectorToolpermissions(Mockito.anyCollection());

		// Act
		ConnectorList list = ConnectorServiceFactory.getConnectorList(tps, service, () -> true, ensured);

		// Assert
		Mockito.verify(tps, Mockito.times(1)).ensureConnectorToolpermissions(Mockito.anyCollection());
		assertEquals(1, list.getConnectors().size());
		assertTrue(ensured.contains("TINYMCE"));
	}

	@Test
	void failedEnsureReleasesClaimedIdsAndListIsStillReturned() throws Throwable {
		// Arrange
		ToolPermissionService tps = Mockito.mock(ToolPermissionService.class);
		Mockito.doThrow(new RuntimeException("boom")).doNothing().when(tps).ensureConnectorToolpermissions(Mockito.anyCollection());
		ConnectorService service = serviceReturning(List.of(connector("TINYMCE")), true);
		Set<String> ensured = new HashSet<>();

		// Act
		ConnectorList first = ConnectorServiceFactory.getConnectorList(tps, service, () -> true, ensured);
		Set<String> afterFailure = new HashSet<>(ensured);
		ConnectorList second = ConnectorServiceFactory.getConnectorList(tps, service, () -> true, ensured);

		// Assert
		assertTrue(afterFailure.isEmpty());
		assertEquals(1, first.getConnectors().size());
		assertEquals(1, second.getConnectors().size());
		Mockito.verify(tps, Mockito.times(2)).ensureConnectorToolpermissions(Mockito.anyCollection());
		assertTrue(ensured.contains("TINYMCE"));
	}
}
