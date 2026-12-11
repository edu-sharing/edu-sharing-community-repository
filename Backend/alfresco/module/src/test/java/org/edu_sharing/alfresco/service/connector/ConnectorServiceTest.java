package org.edu_sharing.alfresco.service.connector;

import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ConnectorServiceTest {

	private static final String TOOLS_URL = "https://connector.example/tools";

	private static ApplicationInfo app(String type, String toolsUrl) {
		ApplicationInfo app = Mockito.mock(ApplicationInfo.class);
		Mockito.when(app.getType()).thenReturn(type);
		Mockito.when(app.getString(ApplicationInfo.KEY_TOOLS_URL, null)).thenReturn(toolsUrl);
		return app;
	}

	private static Connector connector(String id) {
		Connector c = new Connector();
		c.setId(id);
		return c;
	}

	private static ConnectorList hocon() {
		ConnectorList list = new ConnectorList();
		list.setConnectors(new ArrayList<>(List.of(connector("HOCON_TOOL"))));
		SimpleConnector simple = new SimpleConnector();
		simple.setId("SIMPLE");
		list.setSimpleConnectors(new ArrayList<>(List.of(simple)));
		return list;
	}

	private static ConnectorService service(List<ApplicationInfo> apps, AtomicInteger fetches) {
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			fetches.incrementAndGet();
			return ConnectorToolsCacheTest.TINYMCE_RESPONSE;
		}, Clock.systemUTC(), () -> 300_000);
		return new ConnectorService(hocon(), () -> apps, cache);
	}

	@Test
	void noConnectorAppUsesTheConfiguredConnectors() {
		// Arrange
		AtomicInteger fetches = new AtomicInteger();
		ConnectorService service = service(List.of(app(ApplicationInfo.TYPE_REPOSITORY, TOOLS_URL)), fetches);

		// Act
		ConnectorService.Resolved resolved = service.resolve();

		// Assert
		assertFalse(resolved.fromConnector2());
		assertEquals("HOCON_TOOL", resolved.connectorList().getConnectors().get(0).getId());
		assertEquals("SIMPLE", resolved.connectorList().getSimpleConnectors().get(0).getId());
		assertEquals(0, fetches.get());
	}

	@Test
	void connectorAppWithoutToolsUrlUsesTheConfiguredConnectors() {
		// Arrange
		AtomicInteger fetches = new AtomicInteger();
		ConnectorService service = service(List.of(app(ApplicationInfo.TYPE_CONNECTOR, null)), fetches);

		// Act
		ConnectorService.Resolved resolved = service.resolve();

		// Assert
		assertFalse(resolved.fromConnector2());
		assertEquals("HOCON_TOOL", resolved.connectorList().getConnectors().get(0).getId());
		assertEquals("SIMPLE", resolved.connectorList().getSimpleConnectors().get(0).getId());
		assertEquals(0, fetches.get());
	}

	@Test
	void connectorAppWithToolsUrlUsesConnector2AndIgnoresTheConfiguredConnectors() {
		// Arrange
		AtomicInteger fetches = new AtomicInteger();
		ConnectorService service = service(List.of(app(ApplicationInfo.TYPE_CONNECTOR, TOOLS_URL)), fetches);

		// Act
		ConnectorService.Resolved resolved = service.resolve();

		// Assert
		assertTrue(resolved.fromConnector2());
		assertEquals(1, resolved.connectorList().getConnectors().size());
		assertEquals("TINYMCE", resolved.connectorList().getConnectors().get(0).getId());
		assertEquals("SIMPLE", resolved.connectorList().getSimpleConnectors().get(0).getId());
		assertEquals(1, fetches.get());
	}

	@Test
	void severalConnectorAppsWithOneToolsUrlGiveNoConnectors() {
		// Arrange
		AtomicInteger fetches = new AtomicInteger();
		ConnectorService service = service(List.of(app(ApplicationInfo.TYPE_CONNECTOR, null), app(ApplicationInfo.TYPE_CONNECTOR, TOOLS_URL)), fetches);

		// Act
		ConnectorList list = service.getConnectorList();

		// Assert
		assertTrue(list.getConnectors().isEmpty());
		assertEquals("SIMPLE", list.getSimpleConnectors().get(0).getId());
		assertEquals(0, fetches.get());
	}

	@Test
	void severalConnectorAppsWithoutToolsUrlUseTheConfiguredConnectors() {
		// Arrange
		AtomicInteger fetches = new AtomicInteger();
		ConnectorService service = service(List.of(app(ApplicationInfo.TYPE_CONNECTOR, null), app(ApplicationInfo.TYPE_CONNECTOR, null)), fetches);

		// Act
		ConnectorService.Resolved resolved = service.resolve();

		// Assert
		assertFalse(resolved.fromConnector2());
		assertEquals("HOCON_TOOL", resolved.connectorList().getConnectors().get(0).getId());
	}
}
