package org.edu_sharing.repository.server;

import com.typesafe.config.ConfigFactory;
import org.edu_sharing.alfresco.service.config.model.KeyValuePair;
import org.edu_sharing.alfresco.service.config.model.Language;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class StaticSeoHeadTest {
	private static final String BASE = "https://repository.bycs.de/edu-sharing";
	private static final String HTML = "<html><head><meta charset=\"utf-8\" /><title>ByCS</title></head><body><es-app></es-app></body></html>";

	@Test
	void getPage() {
		assertEquals("search", StaticSeoHead.getPage("/edu-sharing/components/search", null));
		assertEquals("search", StaticSeoHead.getPage("/edu-sharing/components/search/", "query=abc"));
		assertEquals("collections", StaticSeoHead.getPage("/edu-sharing/components/collections", "scope=MY"));
		assertEquals("my-page", StaticSeoHead.getPage("/edu-sharing/components/my-page", null));
		assertNull(StaticSeoHead.getPage("/edu-sharing/components/collections", "id=abc-123"));
		assertNull(StaticSeoHead.getPage("/edu-sharing/components/collections", "scope=MY&id=abc-123"));
		assertNull(StaticSeoHead.getPage("/edu-sharing/components/render/abc-123", null));
		assertNull(StaticSeoHead.getPage("/edu-sharing/components/login", null));
		assertNull(StaticSeoHead.getPage("/edu-sharing/components/workspace", null));
		assertNull(StaticSeoHead.getPage("/edu-sharing/index.html", null));
		assertNull(StaticSeoHead.getPage(null, null));
	}

	@Test
	void imageIsAddedAsOpenGraphWithLargeTwitterCard() {
		String html = StaticSeoHead.enrich(HTML, "search", Map.of("SEO.SEARCH.TITLE", "Suche"), "https://repository.example.org/edu-sharing",
				new StaticSeoHead.Image("assets/images/preview.jpg", 1200, 630));
		assertTrue(html.contains("<meta property=\"og:image\" content=\"https://repository.example.org/edu-sharing/assets/images/preview.jpg\">"), html);
		assertTrue(html.contains("<meta property=\"og:image:width\" content=\"1200\">"), html);
		assertTrue(html.contains("<meta property=\"og:image:height\" content=\"630\">"), html);
		assertTrue(html.contains("<meta name=\"twitter:card\" content=\"summary_large_image\">"), html);
	}

	@Test
	void imageWithoutTextsAndSizeStillGivesOpenGraph() {
		String html = StaticSeoHead.enrich(HTML, "my-page", Map.of(), "https://repository.example.org/edu-sharing",
				new StaticSeoHead.Image("https://cdn.example.org/preview.jpg", null, null));
		assertTrue(html.contains("<meta property=\"og:image\" content=\"https://cdn.example.org/preview.jpg\">"), html);
		assertTrue(html.contains("<meta property=\"og:url\" content=\"https://repository.example.org/edu-sharing/components/my-page\">"), html);
		assertFalse(html.contains("og:image:width"), html);
		assertFalse(html.contains("og:image:height"), html);
	}

	@Test
	void imageSizeIsReadFromTheLocalFile(@TempDir Path dir) throws Exception {
		File file = dir.resolve("preview.png").toFile();
		ImageIO.write(new BufferedImage(1200, 630, BufferedImage.TYPE_INT_RGB), "png", file);
		Function<String, String> resolver = path -> dir.toString() + path.replace("/assets/images", "");

		assertEquals(new StaticSeoHead.Image("assets/images/preview.png", 1200, 630),
				StaticSeoHead.withSize(new StaticSeoHead.Image("assets/images/preview.png", null, null), resolver));
		// configured values win
		assertEquals(new StaticSeoHead.Image("/assets/images/preview.png?v=2", 600, 630),
				StaticSeoHead.withSize(new StaticSeoHead.Image("/assets/images/preview.png?v=2", 600, null), resolver));
	}

	@Test
	void imageSizeIsNotReadForExternalOrMissingImages(@TempDir Path dir) throws Exception {
		Function<String, String> resolver = path -> dir.toString() + path;
		StaticSeoHead.Image external = new StaticSeoHead.Image("https://cdn.example.org/preview.png", null, null);
		assertEquals(external, StaticSeoHead.withSize(external, path -> {
			throw new AssertionError("external images must not be resolved");
		}));
		StaticSeoHead.Image missing = new StaticSeoHead.Image("missing.png", null, null);
		assertEquals(missing, StaticSeoHead.withSize(missing, resolver));
		File text = dir.resolve("no-image.png").toFile();
		java.nio.file.Files.writeString(text.toPath(), "<svg/>");
		StaticSeoHead.Image noImage = new StaticSeoHead.Image("no-image.png", null, null);
		assertEquals(noImage, StaticSeoHead.withSize(noImage, resolver));
		assertNull(StaticSeoHead.withSize(null, resolver));
	}

	@Test
	void staticPagesOfTheContextReplaceTheGlobalOnes() {
		var root = ConfigFactory.parseString("""
				angular.sitemap.staticPages: [
				    { path: "components/search", image: { url: "assets/images/seo/default-search.png" } }
				    { path: "components/collections" }
				]
				repository.context.example-archive.angular.sitemap.staticPages: [
				    { path: "components/search", image: { url: "assets/images/seo/archive-search.png" } }
				]
				repository.context."example.org".angular.sitemap.staticPages: []
				""");
		assertEquals("assets/images/seo/archive-search.png",
				StaticSeoHead.getImage(StaticSeoHead.getStaticPages(root, "example-archive"), "search").url());
		assertEquals(1, StaticSeoHead.getStaticPages(root, "example-archive").size());
		assertEquals("assets/images/seo/default-search.png",
				StaticSeoHead.getImage(StaticSeoHead.getStaticPages(root, "example-other"), "search").url());
		assertEquals(2, StaticSeoHead.getStaticPages(root, null).size());
		assertTrue(StaticSeoHead.getStaticPages(root, "example.org").isEmpty());
		assertTrue(StaticSeoHead.getStaticPages(ConfigFactory.empty(), "example-archive").isEmpty());
	}

	@Test
	void imageIsReadFromTheStaticPageEntry() {
		var pages = ConfigFactory.parseString("""
				pages: [
				    { path: "" }
				    { path: "/components/search/", image: { url: "assets/images/search.jpg", width: 1200, height: 630 } }
				    { path: "components/collections" }
				]""").getConfigList("pages");
		assertEquals(new StaticSeoHead.Image("assets/images/search.jpg", 1200, 630), StaticSeoHead.getImage(pages, "search"));
		assertNull(StaticSeoHead.getImage(pages, "collections"));
		assertNull(StaticSeoHead.getImage(pages, "my-page"));
		assertNull(StaticSeoHead.getImage(null, "search"));
	}

	@Test
	void getKeyPrefix() {
		assertEquals("SEO.SEARCH", StaticSeoHead.getKeyPrefix("search"));
		assertEquals("SEO.MY_PAGE", StaticSeoHead.getKeyPrefix("my-page"));
	}

	@Test
	void getLanguage() {
		assertEquals("de", StaticSeoHead.getLanguage(null));
		assertEquals("de", StaticSeoHead.getLanguage(""));
		assertEquals("de", StaticSeoHead.getLanguage("*"));
		assertEquals("en", StaticSeoHead.getLanguage("en-US,en;q=0.9,de;q=0.8"));
		assertEquals("fr", StaticSeoHead.getLanguage("fr;q=0.9"));
	}

	@Test
	void getTextsFallsBackToDefaultLanguage() {
		List<Language> languages = List.of(
				language("de", "SEO.SEARCH.TITLE", "Suche", "SEO.SEARCH.DESCRIPTION", "Beschreibung", "SEARCH.TITLE", "ignored"),
				language("en", "SEO.SEARCH.TITLE", "Search")
		);
		Map<String, String> en = StaticSeoHead.getTexts(languages, "en");
		assertEquals("Search", en.get("SEO.SEARCH.TITLE"));
		assertEquals("Beschreibung", en.get("SEO.SEARCH.DESCRIPTION"));
		assertFalse(en.containsKey("SEARCH.TITLE"));
		assertEquals("Suche", StaticSeoHead.getTexts(languages, "fr").get("SEO.SEARCH.TITLE"));
		assertTrue(StaticSeoHead.getTexts(null, "de").isEmpty());
	}

	@Test
	void enrichSearch() {
		String html = StaticSeoHead.enrich(HTML, "search", Map.of(
				"SEO.SEARCH.TITLE", "Suche | ByCS-Mediathek",
				"SEO.SEARCH.DESCRIPTION", "Materialien finden"
		), BASE);
		assertTrue(html.contains("<title>Suche | ByCS-Mediathek</title>"));
		assertFalse(html.contains("<title>ByCS</title>"));
		assertTrue(html.contains("<link rel=\"canonical\" href=\"" + BASE + "/components/search\">"));
		assertTrue(html.contains("<meta name=\"description\" content=\"Materialien finden\">"));
		assertTrue(html.contains("<meta property=\"og:title\" content=\"Suche | ByCS-Mediathek\">"));
		assertTrue(html.contains("<meta property=\"og:url\" content=\"" + BASE + "/components/search\">"));
		assertTrue(html.indexOf("application/ld+json") < html.indexOf("</head>"));

		String json = html.substring(html.indexOf("application/ld+json\">") + "application/ld+json\">".length(), html.indexOf("</script>"));
		JSONObject site = new JSONObject(json);
		assertEquals("WebSite", site.getString("@type"));
		assertEquals("ByCS-Mediathek", site.getString("name"));
		assertEquals(BASE + "/", site.getString("url"));
		assertEquals(BASE + "/components/search?q={search_term_string}", site.getJSONObject("potentialAction").getString("target"));
	}

	@Test
	void enrichCollectionsWithoutJsonLd() {
		String html = StaticSeoHead.enrich(HTML, "collections", Map.of("SEO.COLLECTIONS.TITLE", "Sammlungen"), BASE);
		assertTrue(html.contains("<title>Sammlungen</title>"));
		assertTrue(html.contains("/components/collections\">"));
		assertFalse(html.contains("ld+json"));
		assertFalse(html.contains("name=\"description\""));
	}

	@Test
	void canonicalOnlyWithoutTexts() {
		String html = StaticSeoHead.enrich(HTML, "search", Map.of(), BASE);
		assertTrue(html.contains("<link rel=\"canonical\" href=\"" + BASE + "/components/search\">"));
		assertTrue(html.contains("<title>ByCS</title>"));
		assertFalse(html.contains("og:"));
		assertFalse(html.contains("ld+json"));
	}

	@Test
	void otherPagesOnlyWithTexts() {
		assertEquals(HTML, StaticSeoHead.enrich(HTML, "my-page", Map.of(), BASE));
		assertEquals(HTML, StaticSeoHead.enrich(HTML, null, Map.of("SEO.SEARCH.TITLE", "x"), BASE));
		String html = StaticSeoHead.enrich(HTML, "my-page", Map.of("SEO.MY_PAGE.DESCRIPTION", "Meine Seite"), BASE);
		assertTrue(html.contains("content=\"Meine Seite\""));
		assertTrue(html.contains("<title>ByCS</title>"));
	}

	@Test
	void escaping() {
		String html = StaticSeoHead.enrich(HTML, "search", Map.of(
				"SEO.SEARCH.TITLE", "<b>A & \"B\"</b> | X</script>",
				"SEO.SEARCH.DESCRIPTION", "\"><script>alert(1)</script>"
		), BASE);
		assertTrue(html.contains("<title>&lt;b&gt;A &amp; &quot;B&quot;&lt;/b&gt; | X&lt;/script&gt;</title>"));
		assertTrue(html.contains("content=\"&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;\""));
		assertFalse(html.contains("<script>alert"));
		// only the closing tag of the json-ld block itself
		assertEquals(html.indexOf("</script>"), html.lastIndexOf("</script>"));
	}

	@Test
	void noHead() {
		assertEquals("<html></html>", StaticSeoHead.enrich("<html></html>", "search", Map.of("SEO.SEARCH.TITLE", "x"), BASE));
	}

	private static Language language(String lang, String... keyValues) {
		Language language = new Language();
		language.language = lang;
		language.string = new ArrayList<>();
		for (int i = 0; i < keyValues.length; i += 2) {
			KeyValuePair pair = new KeyValuePair();
			pair.key = keyValues[i];
			pair.value = keyValues[i + 1];
			language.string.add(pair);
		}
		return language;
	}
}
