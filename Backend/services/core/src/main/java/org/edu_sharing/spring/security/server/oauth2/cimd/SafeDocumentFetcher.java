package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.nimbusds.jose.util.JSONObjectUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.util.Timeout;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fetches a JSON document from an https url without becoming a way into the internal network (F-005 AC-9 to AC-19). Used for the Client ID
 * Metadata Documents and for the {@code jwks_uri} of such a client.
 * <p>
 * Built on Apache HttpClient 5. A {@link DnsResolver} resolves the host through the {@link HostResolver} once, refuses the fetch if any
 * address is special-use (see {@link SpecialUseAddresses}) and hands only the checked addresses to the client, which connects to exactly
 * these while TLS server name and certificate verification use the original host (AC-14, AC-15). Redirects are never followed, the answer
 * is limited in size and time, no cookie and no credentials are sent or kept, connections are not reused. With an egress proxy the proxy
 * resolves and connects; pinning is not possible then (AC-16).
 * <p>
 * Fetches of one url that run in parallel share one request (AC-17); after a failure, or after the fetched document was rejected, the url
 * is not requested again for 60 seconds (AC-18).
 */
@Slf4j
public final class SafeDocumentFetcher {

    /** The most bytes of a body (AC-12). */
    public static final int MAX_BODY_BYTES = 5 * 1024;
    /** AC-11 */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    /** AC-11 */
    public static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    /** AC-18 */
    public static final Duration FAILURE_BACKOFF = Duration.ofSeconds(60);
    /** The sum of all waits of one fetch, so that an answer dripping in byte by byte cannot hold a request for ever. */
    static final Duration TOTAL_TIMEOUT = Duration.ofSeconds(20);
    /** AC-13 */
    public static final String USER_AGENT = "edu-sharing-repository (client id metadata document fetcher)";

    private static final ScheduledExecutorService DEADLINES = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "client-document-fetch-deadline");
        thread.setDaemon(true);
        return thread;
    });

    /** The resolver refused the host; the client reports it as a failed connect, the fetcher turns it into the message of the refusal. */
    private static final class RefusedHostException extends UnknownHostException {
        RefusedHostException(String message) {
            super(message);
        }
    }

    private final ProxySelector proxySelector;
    private final Clock clock;
    private final Duration readTimeout;
    private final CloseableHttpClient pinnedClient;
    private final CloseableHttpClient proxyClient;

    private final Map<String, CompletableFuture<FetchedDocument>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, Instant> retryNotBefore = new ConcurrentHashMap<>();

    /** The fetcher of production: system resolver and proxy selection, default trust, special-use addresses refused. */
    public SafeDocumentFetcher() {
        this(HostResolver.SYSTEM, ProxySelector.getDefault(), defaultSslContext(), Clock.systemUTC(), CONNECT_TIMEOUT, READ_TIMEOUT, false);
    }

    /**
     * The seam of the tests: resolver, proxy selection, trust and clock are injected. {@code allowSpecialUse} exists for tests that connect
     * to a server on the loopback address only; no configuration reaches it.
     */
    SafeDocumentFetcher(HostResolver resolver, ProxySelector proxySelector, SSLContext sslContext, Clock clock, Duration connectTimeout,
                        Duration readTimeout, boolean allowSpecialUse) {
        this.proxySelector = proxySelector;
        this.clock = clock;
        this.readTimeout = readTimeout;
        this.pinnedClient = client(checkedResolver(resolver, allowSpecialUse), sslContext, connectTimeout, readTimeout, null);
        // the proxy host itself is resolved by the system, the target host by the proxy
        this.proxyClient = client(null, sslContext, connectTimeout, readTimeout, this::proxyFor);
        if (proxyFor(URI.create("https://client.example.org/")) != null) {
            log.warn("an egress proxy is configured: client documents are fetched through it, so the address of the host cannot be pinned "
                    + "and checked here; only the exact allow-list of client ids protects against server-side request forgery");
        }
    }

    private static SSLContext defaultSslContext() {
        try {
            return SSLContext.getDefault();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** AC-14, AC-15: resolve once, refuse if any address is special-use, give the client only the checked addresses. */
    private static DnsResolver checkedResolver(HostResolver resolver, boolean allowSpecialUse) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                String bare = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
                InetAddress[] addresses = resolver.resolve(bare);
                if (addresses == null || addresses.length == 0) {
                    throw new UnknownHostException("the host does not resolve");
                }
                if (!allowSpecialUse) {
                    for (InetAddress address : addresses) {
                        if (SpecialUseAddresses.isSpecialUse(address)) {
                            throw new RefusedHostException("refused, the host resolves to the special-use address " + address.getHostAddress());
                        }
                    }
                }
                return addresses;
            }

            @Override
            public String resolveCanonicalHostname(String host) {
                return host;
            }
        };
    }

    private static CloseableHttpClient client(DnsResolver dnsResolver, SSLContext sslContext, Duration connectTimeout, Duration readTimeout,
                                              java.util.function.Function<URI, HttpHost> proxy) {
        PoolingHttpClientConnectionManagerBuilder connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setTlsSocketStrategy(new DefaultClientTlsStrategy(sslContext))
                .setConnectionFactory(ManagedHttpClientConnectionFactory.builder()
                        .http1Config(Http1Config.custom().setMaxLineLength(8 * 1024).setMaxHeaderCount(100).build()).build())
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(connectTimeout.toMillis()))
                        .setSocketTimeout(Timeout.ofMilliseconds(readTimeout.toMillis())).build());
        if (dnsResolver != null) {
            connections.setDnsResolver(dnsResolver);
        }
        return HttpClients.custom()
                .setConnectionManager(connections.build())
                .setRoutePlanner(new DefaultRoutePlanner(null) {
                    @Override
                    protected HttpHost determineProxy(HttpHost target, org.apache.hc.core5.http.protocol.HttpContext context) {
                        return proxy == null ? null : proxy.apply(URI.create(target.toURI()));
                    }
                })
                .setConnectionReuseStrategy((request, response, context) -> false)
                .setUserAgent(USER_AGENT)
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAuthCaching()
                .disableAutomaticRetries()
                .disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(connectTimeout.toMillis()))
                        .setResponseTimeout(Timeout.ofMilliseconds(readTimeout.toMillis())).build())
                .build();
    }

    /**
     * @throws DocumentFetchException if the url is not https, the fetch was refused, failed, or the answer is not HTTP 200 with a JSON object
     *                                of at most {@link #MAX_BODY_BYTES}, or the url failed less than 60 seconds ago
     */
    public FetchedDocument fetch(String url) throws DocumentFetchException {
        URI uri = checkUrl(url);
        Instant retryAt = retryNotBefore.get(url);
        if (retryAt != null && clock.instant().isBefore(retryAt)) {
            throw new DocumentFetchException("not requested, the last fetch failed less than " + FAILURE_BACKOFF.toSeconds() + " seconds ago");
        }
        CompletableFuture<FetchedDocument> own = new CompletableFuture<>();
        CompletableFuture<FetchedDocument> running = inFlight.putIfAbsent(url, own);
        if (running != null) {
            return await(running);
        }
        try {
            FetchedDocument document = fetchNow(uri);
            retryNotBefore.remove(url);
            own.complete(document);
            return document;
        } catch (DocumentFetchException e) {
            fail(url, own, e);
            throw e;
        } catch (RuntimeException e) {
            DocumentFetchException wrapped = new DocumentFetchException("unexpected error: " + e, e);
            fail(url, own, wrapped);
            throw wrapped;
        } finally {
            inFlight.remove(url, own);
        }
    }

    /** AC-18: the document of the url was fetched but is not acceptable; the url is not requested again for 60 seconds. */
    void markRejected(String url) {
        retryNotBefore.put(url, clock.instant().plus(FAILURE_BACKOFF));
    }

    private void fail(String url, CompletableFuture<FetchedDocument> own, DocumentFetchException e) {
        retryNotBefore.put(url, clock.instant().plus(FAILURE_BACKOFF));
        log.warn("client document {} could not be fetched: {}", url, e.getMessage());
        own.completeExceptionally(e);
    }

    private static FetchedDocument await(CompletableFuture<FetchedDocument> running) throws DocumentFetchException {
        try {
            return running.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DocumentFetchException("interrupted while waiting for the fetch of another request", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof DocumentFetchException fetchException) {
                throw fetchException;
            }
            throw new DocumentFetchException("the fetch of another request failed", e.getCause());
        }
    }

    /** AC-9: only https is requested. */
    private static URI checkUrl(String url) throws DocumentFetchException {
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new DocumentFetchException("only https urls are requested: " + safe(url));
            }
            if (uri.getHost() == null || uri.getHost().isEmpty() || uri.getUserInfo() != null) {
                throw new DocumentFetchException("not a url of a host without credentials: " + safe(url));
            }
            return uri;
        } catch (URISyntaxException | NullPointerException e) {
            throw new DocumentFetchException("not a url: " + safe(url));
        }
    }

    private static String safe(String value) {
        String text = value == null ? "null" : value.replaceAll("\\p{Cntrl}", "?");
        return text.length() > 200 ? text.substring(0, 200) + "..." : text;
    }

    private HttpHost proxyFor(URI uri) {
        if (proxySelector == null) {
            return null;
        }
        List<Proxy> proxies = proxySelector.select(uri);
        if (proxies == null) {
            return null;
        }
        return proxies.stream().filter(p -> p.type() == Proxy.Type.HTTP && p.address() instanceof InetSocketAddress).findFirst()
                .map(p -> (InetSocketAddress) p.address())
                .map(a -> a.getAddress() != null ? new HttpHost("http", a.getAddress(), a.getHostString(), a.getPort())
                        : new HttpHost("http", a.getHostString(), a.getPort()))
                .orElse(null);
    }

    private FetchedDocument fetchNow(URI uri) throws DocumentFetchException {
        HttpGet request = new HttpGet(uri);
        request.setHeader(HttpHeaders.ACCEPT, "application/json");
        request.setHeader(HttpHeaders.ACCEPT_ENCODING, "identity");
        AtomicBoolean expired = new AtomicBoolean();
        long deadline = System.nanoTime() + TOTAL_TIMEOUT.toNanos();
        var timer = DEADLINES.schedule(() -> {
            expired.set(true);
            request.cancel();
        }, TOTAL_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
        try {
            CloseableHttpClient client = proxyFor(uri) == null ? pinnedClient : proxyClient;
            try (ClassicHttpResponse response = client.executeOpen(null, request, null)) {
                return readResponse(response, uri.toString(), deadline);
            }
        } catch (IOException e) {
            throw translate(e, expired.get());
        } finally {
            timer.cancel(false);
        }
    }

    private static DocumentFetchException translate(IOException e, boolean expired) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof DocumentFetchException fetchException) {
                return fetchException;
            }
            if (t instanceof RefusedHostException) {
                return new DocumentFetchException(t.getMessage(), e);
            }
            if (t instanceof UnknownHostException) {
                return new DocumentFetchException("the host does not resolve", e);
            }
            if (t instanceof InterruptedIOException || expired) {
                return new DocumentFetchException("timed out", e);
            }
        }
        return new DocumentFetchException("request failed: " + e, e);
    }

    private static FetchedDocument readResponse(ClassicHttpResponse response, String url, long deadline)
            throws IOException, DocumentFetchException {
        int status = response.getCode();
        if (status >= 300 && status < 400) {
            // AC-10
            throw new DocumentFetchException("answered with the redirect " + status + ", which is not followed");
        }
        if (status != 200) {
            throw new DocumentFetchException("answered with HTTP " + status);
        }
        Header encoding = response.getFirstHeader(HttpHeaders.CONTENT_ENCODING);
        if (encoding != null && !"identity".equalsIgnoreCase(encoding.getValue())) {
            throw new DocumentFetchException("the answer has a content encoding");
        }
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            throw new DocumentFetchException("the body is not a JSON object");
        }
        if (entity.getContentLength() > MAX_BODY_BYTES) {
            throw new DocumentFetchException("the body is larger than " + MAX_BODY_BYTES + " bytes");
        }
        byte[] body = readBody(entity.getContent(), deadline);
        Header cacheControl = response.getFirstHeader(HttpHeaders.CACHE_CONTROL);
        return new FetchedDocument(url, new String(body, StandardCharsets.UTF_8), parseJsonObject(body),
                cacheControl == null ? null : cacheControl.getValue());
    }

    /** AC-12: stop at the limit, one byte more is enough to know; the total timeout applies to every read. */
    private static byte[] readBody(InputStream in, long deadline) throws IOException, DocumentFetchException {
        byte[] body = new byte[MAX_BODY_BYTES + 1];
        int length = 0;
        while (length < body.length) {
            if (System.nanoTime() > deadline) {
                throw new java.net.SocketTimeoutException("the fetch took too long");
            }
            int read = in.read(body, length, body.length - length);
            if (read < 0) {
                return java.util.Arrays.copyOf(body, length);
            }
            length += read;
        }
        throw new DocumentFetchException("the body is larger than " + MAX_BODY_BYTES + " bytes");
    }

    /** AC-19: the body is a JSON object. */
    private static Map<String, Object> parseJsonObject(byte[] body) throws DocumentFetchException {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body)).toString();
            String trimmed = text.strip();
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                throw new DocumentFetchException("the body is not a JSON object");
            }
            return JSONObjectUtils.parse(text);
        } catch (CharacterCodingException | ParseException e) {
            throw new DocumentFetchException("the body is not a JSON object");
        }
    }
}
