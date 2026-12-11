package org.edu_sharing.service.connector;

import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.service.connector.Connector;
import org.edu_sharing.alfresco.service.connector.ConnectorList;
import org.edu_sharing.alfresco.service.connector.ConnectorService;
import org.edu_sharing.alfresco.service.connector.SimpleConnector;
import org.edu_sharing.repository.server.MCAlfrescoAPIClient;
import org.edu_sharing.service.toolpermission.ToolPermissionService;
import org.edu_sharing.service.toolpermission.ToolPermissionServiceFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

public class ConnectorServiceFactory {

	private static final Logger logger = Logger.getLogger(ConnectorServiceFactory.class);

	private static String CACHE_KEY = "CONNECTOR_CONFIG";

	/** ids of Connector2 tools whose toolpermissions were already created on this JVM */
	private static final Set<String> ENSURED_TOOLPERMISSIONS = ConcurrentHashMap.newKeySet();

	public static ConnectorService getConnectorService(){
		return new ConnectorService();
	}

	public static ConnectorList getConnectorList(){
		return getConnectorList(ToolPermissionServiceFactory.getInstance());
	}
	public static ConnectorList getConnectorList(ToolPermissionService toolPermissionService){
		return getConnectorList(toolPermissionService, getConnectorService(), ConnectorServiceFactory::isCurrentUserAdmin, ENSURED_TOOLPERMISSIONS);
	}

	private static boolean isCurrentUserAdmin() {
		try {
			return new MCAlfrescoAPIClient().isAdmin();
		} catch (Exception e) {
			return false;
		}
	}

	static ConnectorList getConnectorList(ToolPermissionService toolPermissionService, ConnectorService connectorService,
										   BooleanSupplier isAdmin, Set<String> ensuredToolpermissions){
		ConnectorService.Resolved resolved = connectorService.resolve();
		ConnectorList list = resolved.connectorList();
		if (resolved.fromConnector2()) {
			ensureToolpermissions(toolPermissionService, list, ensuredToolpermissions);
		}

		try{
			if(isAdmin.getAsBoolean()){
				return list;
			}
		}catch(Exception e){

		}

		ConnectorList filteredList = new ConnectorList();

		List<Connector> filteredConnectors = new ArrayList<>();
		for(Connector connector : list.getConnectors()){
			if(toolPermissionService.hasToolPermissionForConnector(connector.getId())){
				filteredConnectors.add(connector);
			}
		}
		filteredList.setConnectors(filteredConnectors);
		if(list.getSimpleConnectors() != null) {
			List<SimpleConnector> simpleConnectors = new ArrayList<>();
			for (SimpleConnector connector : list.getSimpleConnectors()) {
				if (toolPermissionService.hasToolPermissionForConnector(connector.getId())) {
					simpleConnectors.add(connector);
				}
			}
			filteredList.setSimpleConnectors(simpleConnectors);
		}
		return filteredList;
	}

	private static void ensureToolpermissions(ToolPermissionService toolPermissionService, ConnectorList list, Set<String> ensured) {
		// Claim the ids before calling the service: ensuring may recursively request the connector list again
		// (and other threads may run concurrently), those calls must see the ids as taken and skip them.
		List<String> missing = list.getConnectors().stream().map(Connector::getId).distinct()
				.filter(ensured::add).toList();
		if (missing.isEmpty()) {
			return;
		}
		try {
			toolPermissionService.ensureConnectorToolpermissions(missing);
		} catch (Throwable e) {
			// release the claim so that the next call retries
			missing.forEach(ensured::remove);
			logger.error("could not create toolpermissions for connector tools " + missing + ": " + e.getMessage(), e);
		}
	}
}
