package org.edu_sharing.repository.server;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigUtil;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.alfresco.service.config.model.KeyValuePair;
import org.edu_sharing.alfresco.service.config.model.Language;
import org.json.JSONObject;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.File;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Static SEO head for entry pages (e.g. components/search, components/collections without id).
 * Texts are i18n keys from the client.config.xml (global language block, overridable per context):
 * SEO.&lt;PAGE&gt;.TITLE and SEO.&lt;PAGE&gt;.DESCRIPTION, where &lt;PAGE&gt; is the route name in upper case with "-" as "_"
 * (components/search → SEO.SEARCH, components/my-page → SEO.MY_PAGE).
 * The preview image (og:image) is configured with the page in the Lightbend config angular.sitemap.staticPages
 * (e.g. { path: "components/search", image: { url: "assets/images/preview.jpg", width: 1200, height: 630 } }),
 * a context can replace the list via repository.context.&lt;context id&gt;.angular.sitemap.staticPages.
 */
public class StaticSeoHead {
	public static final String DEFAULT_LANGUAGE = "de";
	/** pages which always get a canonical, even without configured texts */
	static final Set<String> CANONICAL_PAGES = Set.of("search", "collections");
	/** pages which are never enriched */
	static final Set<String> IGNORED_PAGES = Set.of("render", "error", "login", "workspace");
	private static final Pattern TITLE = Pattern.compile("<title>.*?</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
	private static final Pattern PAGE = Pattern.compile("/components/([A-Za-z0-9_-]+)/?$");

	public static final String STATIC_PAGES_CONFIG_PATH = "angular.sitemap.staticPages";
	static final String CONTEXT_CONFIG_PATH = "repository.context";

	private StaticSeoHead() {
	}

	/**
	 * the static entry pages (angular.sitemap.staticPages), the list of the context
	 * (repository.context.&lt;context id&gt;.angular.sitemap.staticPages) replaces the global one
	 *
	 * @param contextId id of the current context (client.config.xml), may be null
	 */
	public static List<? extends Config> getStaticPages(Config root, String contextId) {
		if (root == null) {
			return List.of();
		}
		if (StringUtils.isNotBlank(contextId)) {
			String contextPath = CONTEXT_CONFIG_PATH + "." + ConfigUtil.joinPath(contextId) + "." + STATIC_PAGES_CONFIG_PATH;
			if (root.hasPath(contextPath)) {
				return root.getConfigList(contextPath);
			}
		}
		return root.hasPath(STATIC_PAGES_CONFIG_PATH) ? root.getConfigList(STATIC_PAGES_CONFIG_PATH) : List.of();
	}

	/**
	 * preview image of a static page, width and height are optional
	 */
	public record Image(String url, Integer width, Integer height) {
	}

	/** size of local images, key is path + last modified, so a replaced file is read again */
	private static final Map<String, int[]> IMAGE_SIZES = new ConcurrentHashMap<>();

	/**
	 * Fills a missing width / height from the image file itself (read from the image header only, the image is not
	 * decoded). Only relative urls are resolved (files of the webapp), external images are never fetched.
	 *
	 * @param resolver maps the relative url to the file in the webapp (e.g. ServletContext::getRealPath), may return null
	 */
	static Image withSize(Image image, Function<String, String> resolver) {
		if (image == null || (image.width() != null && image.height() != null) || image.url().matches("(?i)^[a-z][a-z0-9+.-]*:.*")) {
			return image;
		}
		try {
			String path = resolver.apply("/" + image.url().replaceAll("^/+", "").replaceAll("[?#].*$", ""));
			int[] size = path == null ? null : readImageSize(new File(path));
			if (size == null) {
				return image;
			}
			return new Image(image.url(), image.width() != null ? image.width() : size[0], image.height() != null ? image.height() : size[1]);
		} catch (Throwable t) {
			return image;
		}
	}

	/**
	 * @return width and height of the image file, null if it is no readable image (e.g. svg)
	 */
	static int[] readImageSize(File file) {
		if (!file.isFile()) {
			return null;
		}
		String key = file.getAbsolutePath() + "@" + file.lastModified();
		int[] cached = IMAGE_SIZES.get(key);
		if (cached != null) {
			return cached;
		}
		try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
			if (in == null) {
				return null;
			}
			Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
			if (!readers.hasNext()) {
				return null;
			}
			ImageReader reader = readers.next();
			try {
				reader.setInput(in, true, true);
				int[] size = new int[]{reader.getWidth(0), reader.getHeight(0)};
				IMAGE_SIZES.put(key, size);
				return size;
			} finally {
				reader.dispose();
			}
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * @return the image of a static page entry (angular.sitemap.staticPages), null if none is configured
	 */
	public static Image readImage(Config page) {
		if (page == null || !page.hasPath("image.url") || StringUtils.isBlank(page.getString("image.url"))) {
			return null;
		}
		return new Image(page.getString("image.url").trim(),
				page.hasPath("image.width") ? page.getInt("image.width") : null,
				page.hasPath("image.height") ? page.getInt("image.height") : null);
	}

	/**
	 * @return the image of the static page entry for the given page name (path "components/&lt;page&gt;"), or null
	 */
	static Image getImage(List<? extends Config> pages, String page) {
		if (pages == null || page == null) {
			return null;
		}
		String path = "components/" + page;
		for (Config entry : pages) {
			String entryPath = entry.hasPath("path") ? entry.getString("path").replaceAll("^/+|/+$", "") : "";
			if (path.equals(entryPath)) {
				return readImage(entry);
			}
		}
		return null;
	}

	/**
	 * @return the url as is if absolute, otherwise relative to the base url (application url)
	 */
	public static String getAbsoluteUrl(String url, String baseUrl) {
		if (url.matches("(?i)^https?://.*")) {
			return url;
		}
		return baseUrl.replaceAll("/$", "") + "/" + url.replaceAll("^/+", "");
	}

	/**
	 * @return the page name of the given request path (e.g. "search"), or null if this is no static entry page
	 */
	static String getPage(String path, String query) {
		if (path == null) {
			return null;
		}
		Matcher matcher = PAGE.matcher(path);
		if (!matcher.find()) {
			return null;
		}
		String page = matcher.group(1);
		if (IGNORED_PAGES.contains(page)) {
			return null;
		}
		// a single collection is handled by the node based seo
		if ("collections".equals(page) && query != null && query.matches("(^|.*&)id=[^&]+.*")) {
			return null;
		}
		return page;
	}

	static String getKeyPrefix(String page) {
		return "SEO." + page.toUpperCase(Locale.ROOT).replace('-', '_');
	}

	/**
	 * first language of the Accept-Language header, default {@link #DEFAULT_LANGUAGE}
	 */
	static String getLanguage(String acceptLanguage) {
		if (StringUtils.isBlank(acceptLanguage)) {
			return DEFAULT_LANGUAGE;
		}
		String first = acceptLanguage.split(",")[0].split(";")[0].trim();
		first = first.split("[-_]")[0].trim().toLowerCase(Locale.ROOT);
		if (first.isEmpty() || "*".equals(first)) {
			return DEFAULT_LANGUAGE;
		}
		return first;
	}

	/**
	 * texts for the language, missing keys are filled from the default language
	 */
	static Map<String, String> getTexts(List<Language> languages, String language) {
		Map<String, String> texts = new HashMap<>();
		addTexts(texts, languages, DEFAULT_LANGUAGE);
		if (!DEFAULT_LANGUAGE.equalsIgnoreCase(language)) {
			addTexts(texts, languages, language);
		}
		return texts;
	}

	private static void addTexts(Map<String, String> texts, List<Language> languages, String language) {
		if (languages == null) {
			return;
		}
		for (Language entry : languages) {
			if (entry.language == null || !entry.language.equalsIgnoreCase(language) || entry.string == null) {
				continue;
			}
			for (KeyValuePair pair : entry.string) {
				if (pair.key != null && pair.key.startsWith("SEO.") && StringUtils.isNotBlank(pair.value)) {
					texts.put(pair.key, pair.value.trim());
				}
			}
		}
	}

	/**
	 * @param baseUrl e.g. https://repository.bycs.de/edu-sharing (without trailing slash)
	 * @return the enriched html, or the unchanged html if nothing is configured for this page
	 */
	static String enrich(String html, String page, Map<String, String> texts, String baseUrl) {
		return enrich(html, page, texts, baseUrl, null);
	}

	/**
	 * @param image preview image of the page (og:image), may be null
	 */
	static String enrich(String html, String page, Map<String, String> texts, String baseUrl, Image image) {
		if (page == null) {
			return html;
		}
		String prefix = getKeyPrefix(page);
		String title = texts.get(prefix + ".TITLE");
		String description = texts.get(prefix + ".DESCRIPTION");
		boolean hasTexts = title != null || description != null;
		boolean hasOpenGraph = hasTexts || image != null;
		if (!hasOpenGraph && !CANONICAL_PAGES.contains(page)) {
			return html;
		}
		String url = baseUrl + "/components/" + page;
		StringBuilder head = new StringBuilder();
		head.append("<link rel=\"canonical\" href=\"").append(escape(url)).append("\">");
		if (hasOpenGraph) {
			if (description != null) {
				head.append("<meta name=\"description\" content=\"").append(escape(description)).append("\">");
			}
			head.append("<meta property=\"og:type\" content=\"website\">");
			head.append("<meta property=\"og:url\" content=\"").append(escape(url)).append("\">");
			if (title != null) {
				head.append("<meta property=\"og:title\" content=\"").append(escape(title)).append("\">");
			}
			if (description != null) {
				head.append("<meta property=\"og:description\" content=\"").append(escape(description)).append("\">");
			}
			if (image != null) {
				head.append("<meta property=\"og:image\" content=\"").append(escape(getAbsoluteUrl(image.url(), baseUrl))).append("\">");
				if (image.width() != null) {
					head.append("<meta property=\"og:image:width\" content=\"").append(image.width()).append("\">");
				}
				if (image.height() != null) {
					head.append("<meta property=\"og:image:height\" content=\"").append(image.height()).append("\">");
				}
			}
			head.append("<meta name=\"twitter:card\" content=\"").append(image != null ? "summary_large_image" : "summary").append("\">");
		}
		if ("search".equals(page) && title != null) {
			head.append("<script type=\"application/ld+json\">").append(getWebSiteJson(title, baseUrl)).append("</script>");
		}
		if (title != null) {
			html = setTitle(html, title);
		}
		return addToHead(head.toString(), html);
	}

	static String getWebSiteJson(String title, String baseUrl) {
		// the site name is the part after the last separator ("Suche | ByCS-Mediathek" → "ByCS-Mediathek")
		String name = title.contains("|") ? title.substring(title.lastIndexOf('|') + 1).trim() : title;
		JSONObject action = new JSONObject();
		action.put("@type", "SearchAction");
		action.put("target", baseUrl + "/components/search?q={search_term_string}");
		action.put("query-input", "required name=search_term_string");
		JSONObject site = new JSONObject();
		site.put("@context", "https://schema.org");
		site.put("@type", "WebSite");
		site.put("name", name);
		site.put("url", baseUrl + "/");
		site.put("potentialAction", action);
		// org.json escapes "</" as "<\/", so the json can't close the script tag
		return site.toString();
	}

	static String setTitle(String html, String title) {
		String tag = "<title>" + escape(title) + "</title>";
		Matcher matcher = TITLE.matcher(html);
		if (matcher.find()) {
			return matcher.replaceFirst(Matcher.quoteReplacement(tag));
		}
		return addToHead(tag, html);
	}

	static String addToHead(String head, String html) {
		int pos = html.indexOf("</head>");
		if (pos < 0) {
			return html;
		}
		return html.substring(0, pos) + head + html.substring(pos);
	}

	private static String escape(String value) {
		StringBuilder sb = new StringBuilder(value.length() + 16);
		for (char c : value.toCharArray()) {
			switch (c) {
				case '&' -> sb.append("&amp;");
				case '<' -> sb.append("&lt;");
				case '>' -> sb.append("&gt;");
				case '"' -> sb.append("&quot;");
				case '\'' -> sb.append("&#39;");
				default -> sb.append(c);
			}
		}
		return sb.toString();
	}
}
