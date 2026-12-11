package org.edu_sharing.alfresco.service.connector;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ConnectorToolsCacheTest {

	static final String URL = "https://connector.example/tools";
	static final String TINYMCE = "{\"id\":\"TINYMCE\",\"icon\":\"edit\",\"showNew\":true,\"onlyDesktop\":false,\"hasViewMode\":true,\"filetypes\":[{\"mimetype\":\"text/html\",\"filetype\":\"html\",\"editorType\":\"tinymce\",\"createable\":true,\"editable\":true}]}";
	static final String TINYMCE_RESPONSE = "{\"connectors\":[" + TINYMCE + "]}";

	static class MutableClock extends Clock {
		volatile long millis = 1_000_000;

		@Override
		public java.time.ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return Instant.ofEpochMilli(millis);
		}

		@Override
		public long millis() {
			return millis;
		}
	}

	@Test
	void mapsTheTinymceEntry() throws Exception {
		// Arrange
		String json = TINYMCE_RESPONSE;

		// Act
		List<Connector> result = ConnectorToolsCache.parse(json);

		// Assert
		assertEquals(1, result.size());
		Connector c = result.get(0);
		assertEquals("TINYMCE", c.getId());
		assertEquals("edit", c.getIcon());
		assertTrue(c.isShowNew());
		assertFalse(c.isOnlyDesktop());
		assertTrue(c.isHasViewMode());
		assertEquals(1, c.getFiletypes().size());
		ConnectorFileType ft = c.getFiletypes().get(0);
		assertEquals("text/html", ft.getMimetype());
		assertEquals("html", ft.getFiletype());
		assertEquals("tinymce", ft.getEditorType());
		assertTrue(ft.isCreateable());
		assertTrue(ft.isEditable());
	}

	@Test
	void ignoresUnknownFields() throws Exception {
		// Arrange
		String json = "{\"version\":2,\"connectors\":[{\"id\":\"TINYMCE\",\"icon\":\"edit\",\"somethingNew\":{\"a\":1},\"filetypes\":[{\"mimetype\":\"text/html\",\"future\":true}]}]}";

		// Act
		List<Connector> result = ConnectorToolsCache.parse(json);

		// Assert
		assertEquals("TINYMCE", result.get(0).getId());
		assertEquals("text/html", result.get(0).getFiletypes().get(0).getMimetype());
	}

	@Test
	void mapsResourceTypeFieldsOfAnH5pEntry() throws Exception {
		// Arrange
		String json = "{\"connectors\":[{\"id\":\"H5P\",\"icon\":\"h5p\",\"showNew\":true,\"onlyDesktop\":false,\"hasViewMode\":false,"
				+ "\"filetypes\":[{\"mimetype\":\"application/zip\",\"filetype\":\"h5p\",\"ccressourcetype\":\"h5p\",\"ccresourcesubtype\":\"interactive\",\"editorType\":\"h5p\",\"createable\":true,\"editable\":true}]}]}";

		// Act
		List<Connector> result = ConnectorToolsCache.parse(json);

		// Assert
		ConnectorFileType ft = result.get(0).getFiletypes().get(0);
		assertEquals("application/zip", ft.getMimetype());
		assertEquals("h5p", ft.getCcressourcetype());
		assertEquals("interactive", ft.getCcresourcesubtype());
	}

	@Test
	void cacheHitWithinTtlAndRefetchAfterTtl() {
		// Arrange
		MutableClock clock = new MutableClock();
		AtomicInteger fetches = new AtomicInteger();
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			fetches.incrementAndGet();
			return TINYMCE_RESPONSE;
		}, clock, () -> 300_000);

		// Act
		cache.getConnectors(URL);
		clock.millis += 299_000;
		List<Connector> withinTtl = cache.getConnectors(URL);
		int fetchesWithinTtl = fetches.get();
		clock.millis += 2_000;
		cache.getConnectors(URL);

		// Assert
		assertEquals(1, fetchesWithinTtl);
		assertEquals("TINYMCE", withinTtl.get(0).getId());
		assertEquals(2, fetches.get());
	}

	@Test
	void changedUrlIsFetchedAgain() {
		// Arrange
		MutableClock clock = new MutableClock();
		List<String> urls = new ArrayList<>();
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			urls.add(url);
			return TINYMCE_RESPONSE;
		}, clock, () -> 300_000);

		// Act
		cache.getConnectors(URL);
		cache.getConnectors(URL + "2");

		// Assert
		assertEquals(List.of(URL, URL + "2"), urls);
	}

	@Test
	void failedRefreshKeepsLastStateAndRetriesOnlyAfterThirtySeconds() {
		// Arrange
		MutableClock clock = new MutableClock();
		AtomicInteger fetches = new AtomicInteger();
		AtomicReference<String> response = new AtomicReference<>(TINYMCE_RESPONSE);
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			fetches.incrementAndGet();
			String r = response.get();
			if (r == null) {
				throw new IllegalStateException("down");
			}
			return r;
		}, clock, () -> 300_000);
		cache.getConnectors(URL);
		clock.millis += 300_000;
		response.set(null);

		// Act
		List<Connector> afterFailure = cache.getConnectors(URL);
		int fetchesAfterFailure = fetches.get();
		clock.millis += 29_000;
		cache.getConnectors(URL);
		int fetchesBeforeRetry = fetches.get();
		response.set("{\"connectors\":[{\"id\":\"ONLY_OFFICE\",\"icon\":\"x\"}]}");
		clock.millis += 2_000;
		List<Connector> afterRetry = cache.getConnectors(URL);

		// Assert
		assertEquals("TINYMCE", afterFailure.get(0).getId());
		assertEquals(2, fetchesAfterFailure);
		assertEquals(2, fetchesBeforeRetry);
		assertEquals(3, fetches.get());
		assertEquals("ONLY_OFFICE", afterRetry.get(0).getId());
	}

	@Test
	void firstFetchFailsGivesEmptyListAndRetriesAfterThirtySeconds() {
		// Arrange
		MutableClock clock = new MutableClock();
		AtomicInteger fetches = new AtomicInteger();
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			if (fetches.incrementAndGet() == 1) {
				return "this is not json";
			}
			return TINYMCE_RESPONSE;
		}, clock, () -> 300_000);

		// Act
		List<Connector> first = cache.getConnectors(URL);
		clock.millis += 29_000;
		List<Connector> beforeRetry = cache.getConnectors(URL);
		int fetchesBeforeRetry = fetches.get();
		clock.millis += 2_000;
		List<Connector> afterRetry = cache.getConnectors(URL);

		// Assert
		assertTrue(first.isEmpty());
		assertTrue(beforeRetry.isEmpty());
		assertEquals(1, fetchesBeforeRetry);
		assertEquals(1, afterRetry.size());
	}

	@Test
	void nullResponseIsAFailure() {
		// Arrange
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> null, new MutableClock(), () -> 300_000);

		// Act
		List<Connector> result = cache.getConnectors(URL);

		// Assert
		assertTrue(result.isEmpty());
	}

	@Test
	void onlyOneThreadFetchesOnExpiredCacheOthersGetThePreviousState() throws Exception {
		// Arrange
		MutableClock clock = new MutableClock();
		AtomicInteger fetches = new AtomicInteger();
		CountDownLatch fetchStarted = new CountDownLatch(1);
		CountDownLatch releaseFetch = new CountDownLatch(1);
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			if (fetches.incrementAndGet() > 1) {
				fetchStarted.countDown();
				releaseFetch.await(10, TimeUnit.SECONDS);
			}
			return TINYMCE_RESPONSE;
		}, clock, () -> 300_000);
		cache.getConnectors(URL);
		clock.millis += 300_000;
		ExecutorService executor = Executors.newFixedThreadPool(21);

		try {
			// Act
			Future<List<Connector>> fetching = executor.submit(() -> cache.getConnectors(URL));
			assertTrue(fetchStarted.await(10, TimeUnit.SECONDS));
			List<Future<List<Connector>>> others = new ArrayList<>();
			for (int i = 0; i < 20; i++) {
				others.add(executor.submit(() -> cache.getConnectors(URL)));
			}
			for (Future<List<Connector>> other : others) {
				// returns while the fetch is still blocked, i.e. nobody waits
				assertEquals("TINYMCE", other.get(5, TimeUnit.SECONDS).get(0).getId());
			}
			releaseFetch.countDown();
			fetching.get(10, TimeUnit.SECONDS);

			// Assert
			assertEquals(2, fetches.get());
		} finally {
			releaseFetch.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void concurrentCallersWithoutAnyStateGetAnEmptyList() throws Exception {
		// Arrange
		CountDownLatch fetchStarted = new CountDownLatch(1);
		CountDownLatch releaseFetch = new CountDownLatch(1);
		AtomicInteger fetches = new AtomicInteger();
		ConnectorToolsCache cache = new ConnectorToolsCache(url -> {
			fetches.incrementAndGet();
			fetchStarted.countDown();
			releaseFetch.await(10, TimeUnit.SECONDS);
			return TINYMCE_RESPONSE;
		}, new MutableClock(), () -> 300_000);
		ExecutorService executor = Executors.newFixedThreadPool(2);

		try {
			// Act
			Future<List<Connector>> fetching = executor.submit(() -> cache.getConnectors(URL));
			assertTrue(fetchStarted.await(10, TimeUnit.SECONDS));
			List<Connector> concurrent = executor.submit(() -> cache.getConnectors(URL)).get(5, TimeUnit.SECONDS);
			releaseFetch.countDown();
			List<Connector> fetched = fetching.get(10, TimeUnit.SECONDS);

			// Assert
			assertTrue(concurrent.isEmpty());
			assertEquals(1, fetched.size());
			assertEquals(1, fetches.get());
		} finally {
			releaseFetch.countDown();
			executor.shutdownNow();
		}
	}
}
