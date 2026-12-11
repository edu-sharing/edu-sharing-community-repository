package org.edu_sharing.alfresco.service.connector;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;
import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.repository.server.tools.http.HttpQueryTool;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Holds the tool list that is fetched from Connector2 ({@code tools_url}), per JVM.
 * <p>
 * When the entry is expired exactly one thread fetches, all other threads get the previous state immediately.
 * A failed fetch keeps the last known state and is retried after {@link #RETRY_AFTER_FAILURE_MILLIS}.
 */
public class ConnectorToolsCache {

	/** fetches the raw json of the given url, may throw or return null on failure */
	@FunctionalInterface
	public interface Fetcher {
		String fetch(String url) throws Exception;
	}

	public static final long RETRY_AFTER_FAILURE_MILLIS = 30_000;
	static final String CONFIG_CACHE_SECONDS = "connector.tools.cacheSeconds";
	static final long DEFAULT_CACHE_SECONDS = 300;
	private static final int HTTP_TIMEOUT_MILLIS = 10_000;

	private static final Logger logger = Logger.getLogger(ConnectorToolsCache.class);
	private static final ObjectMapper MAPPER = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

	private static final ConnectorToolsCache INSTANCE = new ConnectorToolsCache(
			ConnectorToolsCache::fetchViaHttp, Clock.systemUTC(), ConnectorToolsCache::configuredCacheMillis);

	public static ConnectorToolsCache getInstance() {
		return INSTANCE;
	}

	private record State(String url, List<Connector> connectors, long nextRefreshAt) {
	}

	private static class ToolsResponse {
		public List<Connector> connectors;
	}

	private final Fetcher fetcher;
	private final Clock clock;
	private final LongSupplier ttlMillis;
	private final ReentrantLock lock = new ReentrantLock();
	private volatile State state;

	public ConnectorToolsCache(Fetcher fetcher, Clock clock, LongSupplier ttlMillis) {
		this.fetcher = fetcher;
		this.clock = clock;
		this.ttlMillis = ttlMillis;
	}

	public List<Connector> getConnectors(String toolsUrl) {
		State current = state;
		List<Connector> previous = current != null && current.url().equals(toolsUrl) ? current.connectors() : Collections.emptyList();
		if (current != null && current.url().equals(toolsUrl) && clock.millis() < current.nextRefreshAt()) {
			return previous;
		}
		if (!lock.tryLock()) {
			// somebody else is fetching, do not wait
			return previous;
		}
		try {
			// may have been refreshed between the check above and getting the lock
			current = state;
			if (current != null && current.url().equals(toolsUrl) && clock.millis() < current.nextRefreshAt()) {
				return current.connectors();
			}
			List<Connector> fetched = fetch(toolsUrl);
			State next;
			if (fetched != null) {
				next = new State(toolsUrl, fetched, clock.millis() + ttlMillis.getAsLong());
			} else {
				next = new State(toolsUrl, previous, clock.millis() + RETRY_AFTER_FAILURE_MILLIS);
			}
			state = next;
			return next.connectors();
		} finally {
			lock.unlock();
		}
	}

	/** @return the parsed connectors or null if the fetch failed */
	private List<Connector> fetch(String toolsUrl) {
		try {
			String json = fetcher.fetch(toolsUrl);
			if (StringUtils.isBlank(json)) {
				logger.warn("tools of connector could not be fetched from " + toolsUrl + ": empty response");
				return null;
			}
			return parse(json);
		} catch (Exception e) {
			logger.warn("tools of connector could not be fetched from " + toolsUrl + ": " + e.getMessage());
			return null;
		}
	}

	static List<Connector> parse(String json) throws Exception {
		ToolsResponse response = MAPPER.readValue(json, ToolsResponse.class);
		if (response == null || response.connectors == null) {
			throw new IllegalArgumentException("response contains no connectors");
		}
		List<Connector> result = new ArrayList<>();
		for (Connector connector : response.connectors) {
			if (connector == null || StringUtils.isBlank(connector.getId())) {
				logger.warn("ignoring connector without id in tools response");
				continue;
			}
			if (connector.getFiletypes() == null) {
				connector.setFiletypes(new ArrayList<>());
			}
			result.add(connector);
		}
		return Collections.unmodifiableList(result);
	}

	private static String fetchViaHttp(String url) {
		HttpQueryTool httpQueryTool = new HttpQueryTool();
		httpQueryTool.setTimeout(HTTP_TIMEOUT_MILLIS);
		return httpQueryTool.query(url);
	}

	private static long configuredCacheMillis() {
		long seconds = DEFAULT_CACHE_SECONDS;
		try {
			if (LightbendConfigLoader.get().hasPath(CONFIG_CACHE_SECONDS)) {
				seconds = LightbendConfigLoader.get().getLong(CONFIG_CACHE_SECONDS);
			}
		} catch (Exception e) {
			logger.warn("invalid " + CONFIG_CACHE_SECONDS + ", using " + DEFAULT_CACHE_SECONDS + ": " + e.getMessage());
		}
		return seconds * 1000;
	}
}
