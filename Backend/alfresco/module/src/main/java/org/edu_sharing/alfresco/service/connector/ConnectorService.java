package org.edu_sharing.alfresco.service.connector;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigBeanFactory;
import org.apache.commons.lang3.StringUtils;
import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

public class ConnectorService implements Serializable {

	private static final Logger logger = Logger.getLogger(ConnectorService.class);

	public static final String ID_ONYX = "ONYX";

	public static final String ID_ONLY_OFFICE = "ONLY_OFFICE";

	public static final String ID_TINYMCE = "TINYMCE";

	/**
	 * @param connectorList the list to use
	 * @param fromConnector2 true if the tools (connectors) come from Connector2 instead of the config
	 */
	public record Resolved(ConnectorList connectorList, boolean fromConnector2) {
	}

	ConnectorList connectorList;

	private final transient Supplier<Collection<ApplicationInfo>> apps;
	private final transient ConnectorToolsCache toolsCache;

	public ConnectorService(){
		this(loadConfiguredList(), () -> ApplicationInfoList.getApplicationInfos().values(), ConnectorToolsCache.getInstance());
	}

	ConnectorService(ConnectorList connectorList, Supplier<Collection<ApplicationInfo>> apps, ConnectorToolsCache toolsCache) {
		this.connectorList = connectorList;
		this.apps = apps;
		this.toolsCache = toolsCache;
	}

	private static ConnectorList loadConfiguredList() {
		Config config= LightbendConfigLoader.get().getConfig("connectorList");
		return ConfigBeanFactory.create(config,ConnectorList.class);
	}

	public ConnectorList getConnectorList() {
		return resolve().connectorList();
	}

	/**
	 * With a connector app that has a {@code tools_url} (Connector2) the tools come from there and the configured
	 * {@code connectors} are ignored. Otherwise (old connector) the configured list is used.
	 * {@code simpleConnectors} always come from the config.
	 */
	public Resolved resolve() {
		List<ApplicationInfo> connectorApps = ConnectorAppSelector.connectorApps(apps.get());
		if (connectorApps.size() > 1 && connectorApps.stream().anyMatch(a -> StringUtils.isNotBlank(toolsUrl(a)))) {
			logger.error("several connector apps are registered and at least one uses " + ApplicationInfo.KEY_TOOLS_URL
					+ ": an old and a new connector must not be registered at the same time, no tools available");
			return new Resolved(withConnectors(new ArrayList<>()), true);
		}
		if (connectorApps.size() == 1) {
			String toolsUrl = toolsUrl(connectorApps.get(0));
			if (StringUtils.isNotBlank(toolsUrl)) {
				return new Resolved(withConnectors(new ArrayList<>(toolsCache.getConnectors(toolsUrl))), true);
			}
		}
		return new Resolved(connectorList, false);
	}

	private static String toolsUrl(ApplicationInfo app) {
		return app.getString(ApplicationInfo.KEY_TOOLS_URL, null);
	}

	private ConnectorList withConnectors(List<Connector> connectors) {
		ConnectorList result = new ConnectorList();
		result.setConnectors(connectors);
		result.setSimpleConnectors(connectorList.getSimpleConnectors());
		return result;
	}
}
