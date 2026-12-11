package org.edu_sharing.alfresco.service.connector;

import org.edu_sharing.repository.server.tools.ApplicationInfo;

import java.util.Collection;
import java.util.List;

/**
 * Selects the app that is registered as connector (used for the launch and for the tool list).
 */
public class ConnectorAppSelector {

	/**
	 * The app that is registered as connector and receives the launch.
	 * <ul>
	 *   <li>exactly one: that one</li>
	 *   <li>several, at least one with {@code launch_method=signed}: not allowed (old and new connector at the same time), {@link ConnectorSelectionException}</li>
	 *   <li>several, none signed: the last one as before, flagged in {@link ConnectorAppSelection#legacyAmbiguous()} (deprecated)</li>
	 *   <li>none: {@link ConnectorSelectionException}</li>
	 * </ul>
	 * The order is the one of the given collection.
	 */
	public static ConnectorAppSelection selectConnectorApp(Collection<ApplicationInfo> apps) throws ConnectorSelectionException {
		List<ApplicationInfo> connectors = connectorApps(apps);
		if (connectors.isEmpty()) {
			throw new ConnectorSelectionException("no connector appinfo registered");
		}
		if (connectors.size() == 1) {
			return new ConnectorAppSelection(connectors.get(0), false);
		}
		if (connectors.stream().anyMatch(ConnectorAppSelector::isSigned)) {
			throw new ConnectorSelectionException("several connector apps are registered and at least one uses launch_method="
					+ ApplicationInfo.LAUNCH_METHOD_SIGNED + ": an old and a new connector must not be registered at the same time");
		}
		return new ConnectorAppSelection(connectors.get(connectors.size() - 1), true);
	}

	public static List<ApplicationInfo> connectorApps(Collection<ApplicationInfo> apps) {
		return apps.stream().filter(a -> ApplicationInfo.TYPE_CONNECTOR.equals(a.getType())).toList();
	}

	public static boolean isSigned(ApplicationInfo app) {
		return ApplicationInfo.LAUNCH_METHOD_SIGNED.equals(app.getString(ApplicationInfo.KEY_LAUNCH_METHOD, null));
	}

	public record ConnectorAppSelection(ApplicationInfo appInfo, boolean legacyAmbiguous) {
	}

	public static class ConnectorSelectionException extends Exception {
		public ConnectorSelectionException(String message) {
			super(message);
		}
	}
}
