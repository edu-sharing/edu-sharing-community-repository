package org.edu_sharing.spring.security.server.oauth2.cimd;

import ch.qos.logback.classic.Level;
import com.sun.net.httpserver.HttpExchange;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafeDocumentFetcherTest {

    private final TestClock clock = new TestClock();

    @ParameterizedTest
    @ValueSource(strings = {"http://client.example.org/doc", "ftp://client.example.org/doc", "file:///etc/passwd", "//client.example.org/doc",
            "client.example.org/doc", "javascript:alert(1)", "", "https:///doc", "https://user:pw@client.example.org/doc"})
    @DisplayName("F-005 AC-9 requests https urls only")
    void requestsHttpsUrlsOnly(String url) throws Exception {
        // Arrange
        AtomicInteger resolved = new AtomicInteger();
        SafeDocumentFetcher fetcher = new SafeDocumentFetcher(host -> {
            resolved.incrementAndGet();
            return new InetAddress[]{InetAddress.getLoopbackAddress()};
        }, TestHttpsServer.NO_PROXY, javax.net.ssl.SSLContext.getDefault(), clock,
                Duration.ofSeconds(1), Duration.ofSeconds(1), true);

        // Act
        DocumentFetchException e = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(url));

        // Assert
        assertNotNull(e.getMessage());
        assertEquals(0, resolved.get(), "not even the host is resolved");
    }

    @Test
    @DisplayName("F-005 AC-9 requests https urls only")
    void aPlainHttpUrlOfALiveServerIsNeverRequested() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/doc", 200, "{}");
            SafeDocumentFetcher fetcher = server.fetcher(clock);

            // Act
            assertThrows(DocumentFetchException.class, () -> fetcher.fetch("http://" + TestHttpsServer.HOST + ":" + server.port() + "/doc"));

            // Assert
            assertEquals(0, server.requestCount("/doc"));
        }
    }

    @Test
    @DisplayName("F-005 AC-10 does not follow a redirect")
    void doesNotFollowARedirect() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/doc", 302, "", "Location", server.url("/elsewhere"));
            server.respond("/elsewhere", 200, "{}");
            SafeDocumentFetcher fetcher = server.fetcher(clock);

            // Act
            DocumentFetchException e = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/doc")));

            // Assert
            assertTrue(e.getMessage().contains("redirect"));
            assertEquals(1, server.requestCount("/doc"));
            assertEquals(0, server.requestCount("/elsewhere"));
        }
    }

    @Test
    @DisplayName("F-005 AC-11 times out after five seconds")
    void timesOutAfterFiveSeconds() throws Exception {
        // Arrange
        assertEquals(Duration.ofSeconds(5), SafeDocumentFetcher.CONNECT_TIMEOUT);
        assertEquals(Duration.ofSeconds(5), SafeDocumentFetcher.READ_TIMEOUT);
        CountDownLatch release = new CountDownLatch(1);
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.on("/slow", exchange -> {
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                TestHttpsServer.send(exchange, 200, "{}");
            });
            SafeDocumentFetcher fetcher = server.fetcher(clock);
            long start = System.nanoTime();

            // Act
            DocumentFetchException e = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/slow")));
            long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();

            // Assert
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
            assertTrue(seconds >= 4 && seconds <= 8, "took " + seconds + " seconds");
            release.countDown();
        }
    }

    @Test
    @DisplayName("F-005 AC-11 times out after five seconds")
    void aServerThatNeverAnswersTheHandshakeIsAnErrorToo() throws Exception {
        // Arrange
        try (ServerSocket silent = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
             TestHttpsServer server = new TestHttpsServer()) {
            SafeDocumentFetcher fetcher = server.fetcher(clock, Duration.ofMillis(300), Duration.ofMillis(300));
            long start = System.nanoTime();

            // Act
            DocumentFetchException e = assertThrows(DocumentFetchException.class,
                    () -> fetcher.fetch("https://" + TestHttpsServer.HOST + ":" + silent.getLocalPort() + "/doc"));

            // Assert
            assertTrue(e.getMessage().contains("timed out"), e.getMessage());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 3000);
        }
    }

    @Test
    @DisplayName("F-005 AC-12 refuses a body above the size limit")
    void refusesABodyAboveTheSizeLimit() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/exact", 200, jsonOfSize(SafeDocumentFetcher.MAX_BODY_BYTES));
            server.respond("/large", 200, jsonOfSize(SafeDocumentFetcher.MAX_BODY_BYTES + 1));
            // no content length: the answer is chunked and never ends
            server.on("/endless", exchange -> {
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    byte[] chunk = new byte[1024];
                    java.util.Arrays.fill(chunk, (byte) ' ');
                    for (int i = 0; i < 100_000; i++) {
                        out.write(chunk);
                    }
                } catch (IOException e) {
                    // the fetcher stopped reading
                }
            });
            SafeDocumentFetcher fetcher = server.fetcher(clock);

            // Act
            FetchedDocument exact = fetcher.fetch(server.url("/exact"));
            DocumentFetchException large = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/large")));
            DocumentFetchException endless = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/endless")));

            // Assert
            assertEquals(SafeDocumentFetcher.MAX_BODY_BYTES, exact.body().length());
            assertTrue(large.getMessage().contains("larger"));
            assertTrue(endless.getMessage().contains("larger"));
        }
    }

    @Test
    @DisplayName("F-005 AC-13 sends the plain request headers and keeps no cookie")
    void sendsThePlainRequestHeadersAndKeepsNoCookie() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/doc", 200, "{}", "Set-Cookie", "session=abc; Path=/");
            SafeDocumentFetcher fetcher = server.fetcher(clock);

            // Act
            fetcher.fetch(server.url("/doc"));
            fetcher.fetch(server.url("/doc"));

            // Assert
            assertEquals(2, server.requests().size());
            for (TestHttpsServer.Request request : server.requests()) {
                assertEquals("application/json", request.header("Accept"));
                assertTrue(request.header("User-agent").startsWith("edu-sharing-repository"), request.header("User-agent"));
                assertNull(request.header("Cookie"));
                assertNull(request.header("Authorization"));
            }
        }
    }

    @Test
    @DisplayName("F-005 AC-14 refuses a host that resolves to a special-use address")
    void refusesAHostThatResolvesToASpecialUseAddress() throws Exception {
        // Arrange
        AtomicInteger connections = new AtomicInteger();
        try (ServerSocket listening = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                try {
                    while (true) {
                        listening.accept().close();
                        connections.incrementAndGet();
                    }
                } catch (IOException e) {
                    // closed
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            String url = "https://" + TestHttpsServer.HOST + ":" + listening.getLocalPort() + "/doc";
            List<InetAddress[]> answers = List.of(
                    new InetAddress[]{InetAddress.getByName("127.0.0.1")},
                    new InetAddress[]{InetAddress.getByName("10.0.0.5")},
                    new InetAddress[]{InetAddress.getByName("192.168.1.1")},
                    new InetAddress[]{InetAddress.getByName("169.254.169.254")},
                    new InetAddress[]{InetAddress.getByName("100.64.0.1")},
                    new InetAddress[]{InetAddress.getByName("224.0.0.1")},
                    new InetAddress[]{InetAddress.getByName("0.0.0.0")},
                    new InetAddress[]{InetAddress.getByName("::1")},
                    new InetAddress[]{InetAddress.getByName("fd00::1")},
                    new InetAddress[]{InetAddress.getByName("fe80::1")},
                    new InetAddress[]{InetAddress.getByName("::ffff:127.0.0.1")},
                    // one public address does not make a special-use address in the same answer acceptable
                    new InetAddress[]{InetAddress.getByName("93.184.216.34"), InetAddress.getByName("127.0.0.1")});

            for (InetAddress[] answer : answers) {
                SafeDocumentFetcher fetcher = new SafeDocumentFetcher(host -> answer, TestHttpsServer.NO_PROXY,
                        javax.net.ssl.SSLContext.getDefault(), clock,
                        Duration.ofSeconds(1), Duration.ofSeconds(1), false);

                // Act
                DocumentFetchException e = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(url));

                // Assert
                assertTrue(e.getMessage().contains("special-use"), e.getMessage());
            }
            Thread.sleep(200);
            assertEquals(0, connections.get(), "no connection is opened");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"93.184.216.34", "8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700:4700::1111"})
    @DisplayName("F-005 AC-14 refuses a host that resolves to a special-use address")
    void aPublicAddressIsNotSpecialUse(String address) throws Exception {
        // Arrange / Act / Assert
        assertFalse(SpecialUseAddresses.isSpecialUse(InetAddress.getByName(address)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "127.255.255.254", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.0.1", "169.254.1.1",
            "100.64.0.0", "100.127.255.255", "224.0.0.1", "239.255.255.255", "0.0.0.0", "255.255.255.255", "::", "::1", "fc00::1", "fdff::1",
            "fe80::1", "ff02::1", "::ffff:10.0.0.1", "::ffff:127.0.0.1"})
    @DisplayName("F-005 AC-14 refuses a host that resolves to a special-use address")
    void aSpecialUseAddressIsRecognised(String address) throws Exception {
        // Arrange / Act / Assert
        assertTrue(SpecialUseAddresses.isSpecialUse(InetAddress.getByName(address)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"::2", "::a00:1", "64:ff9b:1::1", "64:ff9b:1:ffff::1", "3fff::1", "3fff:fff:ffff::1", "5f00::1", "5f00:ffff::1"})
    @DisplayName("F-008 AC-35 the list of special use addresses also has ::/96, 64:ff9b:1::/48, 3fff::/20 and 5f00::/16")
    void theNewSpecialUseRangesAreRecognised(String address) throws Exception {
        // Arrange
        InetAddress candidate = InetAddress.getByName(address);

        // Act
        boolean special = SpecialUseAddresses.isSpecialUse(candidate);

        // Assert
        assertTrue(special, address);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3fff:1000::1", "5f01::1", "5eff::1", "64:ff9b:2::1", "2606:4700:4700::1111"})
    @DisplayName("F-008 AC-35 an address next to the new special use ranges is not special use")
    void anAddressNextToTheNewRangesIsNotSpecialUse(String address) throws Exception {
        // Arrange
        InetAddress candidate = InetAddress.getByName(address);

        // Act
        boolean special = SpecialUseAddresses.isSpecialUse(candidate);

        // Assert
        assertFalse(special, address);
    }

    @ParameterizedTest
    @ValueSource(strings = {"::2", "64:ff9b:1::1", "3fff::1", "5f00::1"})
    @DisplayName("F-008 AC-35 a host that resolves to one of the new special use ranges is not fetched")
    void aHostInTheNewRangesIsNotFetched(String address) throws Exception {
        // Arrange
        AtomicInteger connections = new AtomicInteger();
        try (ServerSocket listening = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                try {
                    while (true) {
                        listening.accept().close();
                        connections.incrementAndGet();
                    }
                } catch (IOException e) {
                    // closed
                }
            });
            acceptor.setDaemon(true);
            acceptor.start();
            String url = "https://" + TestHttpsServer.HOST + ":" + listening.getLocalPort() + "/doc";
            InetAddress[] answer = {InetAddress.getByName(address)};
            SafeDocumentFetcher fetcher = new SafeDocumentFetcher(host -> answer, TestHttpsServer.NO_PROXY,
                    javax.net.ssl.SSLContext.getDefault(), clock, Duration.ofSeconds(1), Duration.ofSeconds(1), false);

            // Act
            DocumentFetchException e = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(url));

            // Assert
            assertTrue(e.getMessage().contains("special-use"), e.getMessage());
            Thread.sleep(100);
            assertEquals(0, connections.get(), "no connection is opened");
        }
    }

    @Test
    @DisplayName("F-005 AC-15 connects to the checked address and verifies the original host")
    void connectsToTheCheckedAddressAndVerifiesTheOriginalHost() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/doc", 200, "{\"a\":1}");
            List<String> resolved = new CopyOnWriteArrayList<>();
            // the first answer is the checked address, a second resolution would give an address nobody listens on
            SafeDocumentFetcher fetcher = new SafeDocumentFetcher(host -> {
                resolved.add(host);
                return new InetAddress[]{resolved.size() == 1 ? InetAddress.getLoopbackAddress() : InetAddress.getByName("192.0.2.1")};
            }, TestHttpsServer.NO_PROXY, server.sslContext(), clock, Duration.ofSeconds(2), Duration.ofSeconds(2), true);

            // Act
            FetchedDocument document = fetcher.fetch(server.url("/doc"));
            DocumentFetchException otherHost = assertThrows(DocumentFetchException.class,
                    () -> fetcher.fetch("https://other.example.org:" + server.port() + "/doc"));

            // Assert
            assertEquals(1L, document.json().get("a"));
            assertEquals(List.of(TestHttpsServer.HOST, "other.example.org"), resolved, "one resolution per fetch");
            assertEquals(List.of(TestHttpsServer.HOST), server.serverNames().subList(0, 1), "the TLS server name is the original host");
            assertEquals(TestHttpsServer.HOST + ":" + server.port(), server.requests().get(0).header("Host"));
            // the certificate is valid for client.example.org only: the loopback address is where it was connected, not who it claims to be
            assertEquals(1, server.requestCount("/doc"), "the other host never got to send a request");
            // 192.0.2.1 is unreachable at once on some networks and a connect that times out on others (a VPN default route)
            assertTrue(otherHost.getMessage().contains("request failed") || otherHost.getMessage().contains("timed out"), otherHost.getMessage());
        }
    }

    @Test
    @DisplayName("F-005 AC-16 uses the egress proxy and logs that pinning is off")
    void usesTheEgressProxyAndLogsThatPinningIsOff() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer();
             ServerSocket proxySocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
             LogCapture log = new LogCapture(SafeDocumentFetcher.class)) {
            server.respond("/doc", 200, "{\"via\":\"proxy\"}");
            List<String> connectLines = new CopyOnWriteArrayList<>();
            Thread proxy = new Thread(() -> {
                try {
                    while (true) {
                        Socket client = proxySocket.accept();
                        Thread handler = new Thread(() -> tunnel(client, server.port(), connectLines));
                        handler.setDaemon(true);
                        handler.start();
                    }
                } catch (IOException e) {
                    // closed
                }
            });
            proxy.setDaemon(true);
            proxy.start();
            ProxySelector selector = new ProxySelector() {
                @Override
                public List<Proxy> select(URI uri) {
                    return List.of(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(InetAddress.getLoopbackAddress(), proxySocket.getLocalPort())));
                }

                @Override
                public void connectFailed(URI uri, java.net.SocketAddress sa, IOException ioe) {
                }
            };
            // the host is not resolved here: the proxy does that
            SafeDocumentFetcher fetcher = new SafeDocumentFetcher(host -> {
                throw new UnknownHostException("must not be resolved: " + host);
            }, selector, server.sslContext(), clock, Duration.ofSeconds(2), Duration.ofSeconds(2), false);

            // Act
            FetchedDocument first = fetcher.fetch(server.url("/doc"));
            FetchedDocument second = fetcher.fetch(server.url("/doc"));

            // Assert
            assertEquals("proxy", first.json().get("via"));
            assertEquals("proxy", second.json().get("via"));
            assertEquals("CONNECT " + TestHttpsServer.HOST + ":" + server.port() + " HTTP/1.1", connectLines.get(0));
            List<String> warnings = log.messages(Level.WARN).stream().filter(m -> m.contains("egress proxy")).toList();
            assertEquals(1, warnings.size(), "logged once, at startup");
            assertTrue(warnings.get(0).contains("pinned"));
        }
    }

    /** A minimal CONNECT proxy: answers 200 and pipes the bytes to the server on the given port. */
    private static void tunnel(Socket client, int serverPort, List<String> connectLines) {
        try (client; Socket upstream = new Socket(InetAddress.getLoopbackAddress(), serverPort)) {
            InputStream in = client.getInputStream();
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                int b = in.read();
                if (b == -1) {
                    return;
                }
                head.append((char) b);
            }
            connectLines.add(head.substring(0, head.indexOf("\r\n")));
            client.getOutputStream().write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
            Thread back = new Thread(() -> {
                try {
                    upstream.getInputStream().transferTo(client.getOutputStream());
                } catch (IOException e) {
                    // closed
                }
            });
            back.setDaemon(true);
            back.start();
            in.transferTo(upstream.getOutputStream());
            back.join(2000);
        } catch (IOException | InterruptedException e) {
            // closed
        }
    }

    @Test
    @DisplayName("F-005 AC-17 coalesces parallel fetches of one url")
    void coalescesParallelFetchesOfOneUrl() throws Exception {
        // Arrange
        CountDownLatch release = new CountDownLatch(1);
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.on("/doc", exchange -> {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                TestHttpsServer.send(exchange, 200, "{\"a\":1}");
            });
            SafeDocumentFetcher fetcher = server.fetcher(clock);
            ExecutorService executor = Executors.newFixedThreadPool(8);

            // Act
            List<Future<FetchedDocument>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(executor.submit(() -> fetcher.fetch(server.url("/doc"))));
            }
            Thread.sleep(700);
            release.countDown();
            for (Future<FetchedDocument> result : results) {
                assertEquals(1L, result.get(10, TimeUnit.SECONDS).json().get("a"));
            }
            executor.shutdownNow();

            // Assert
            assertEquals(1, server.requestCount("/doc"));
        }
    }

    @Test
    @DisplayName("F-005 AC-18 does not refetch a failed url for 60 seconds")
    void doesNotRefetchAFailedUrlFor60Seconds() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            AtomicInteger status = new AtomicInteger(500);
            server.on("/doc", exchange -> TestHttpsServer.send(exchange, status.get(), "{}"));
            SafeDocumentFetcher fetcher = server.fetcher(clock);

            // Act
            assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/doc")));
            DocumentFetchException immediately = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/doc")));
            clock.advance(Duration.ofSeconds(59));
            assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/doc")));
            int requestsInWindow = server.requestCount("/doc");
            status.set(200);
            clock.advance(Duration.ofSeconds(2));
            FetchedDocument afterwards = fetcher.fetch(server.url("/doc"));

            // Assert
            assertEquals(1, requestsInWindow, "no request in the 60 seconds");
            assertTrue(immediately.getMessage().contains("60 seconds"));
            assertNotNull(afterwards);
            assertEquals(2, server.requestCount("/doc"));
        }
    }

    @Test
    @DisplayName("F-005 AC-18 does not refetch a rejected url for 60 seconds")
    void doesNotRefetchARejectedUrlFor60Seconds() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/doc", 200, "{}");
            SafeDocumentFetcher fetcher = server.fetcher(clock);
            fetcher.fetch(server.url("/doc"));

            // Act
            fetcher.markRejected(server.url("/doc"));
            DocumentFetchException immediately = assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/doc")));
            clock.advance(Duration.ofSeconds(59));
            assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url("/doc")));
            int requestsInWindow = server.requestCount("/doc");
            clock.advance(Duration.ofSeconds(2));
            FetchedDocument afterwards = fetcher.fetch(server.url("/doc"));

            // Assert
            assertEquals(1, requestsInWindow, "no request in the 60 seconds");
            assertTrue(immediately.getMessage().contains("60 seconds"));
            assertNotNull(afterwards);
            assertEquals(2, server.requestCount("/doc"));
        }
    }

    @Test
    @DisplayName("F-005 AC-19 treats an answer other than 200 with a json object as an error")
    void treatsAnAnswerOtherThan200WithAJsonObjectAsAnError() throws Exception {
        // Arrange
        try (TestHttpsServer server = new TestHttpsServer()) {
            server.respond("/ok", 200, "{\"a\":\"b\"}", "Cache-Control", "max-age=600");
            server.respond("/204", 204, "");
            server.respond("/404", 404, "{}");
            server.respond("/410", 410, "{}");
            server.respond("/500", 500, "{}");
            server.respond("/array", 200, "[]");
            server.respond("/string", 200, "\"text\"");
            server.respond("/text", 200, "not json");
            server.respond("/empty", 200, "");
            server.respond("/encoded", 200, "{}", "Content-Encoding", "gzip");
            // chunked, without content length
            server.on("/chunked", exchange -> {
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write("{\"chunked\":".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    out.write("true}".getBytes(StandardCharsets.UTF_8));
                }
            });
            SafeDocumentFetcher fetcher = server.fetcher(clock);

            // Act
            FetchedDocument ok = fetcher.fetch(server.url("/ok"));
            FetchedDocument chunked = fetcher.fetch(server.url("/chunked"));

            // Assert
            assertEquals("b", ok.json().get("a"));
            assertEquals("max-age=600", ok.cacheControl());
            assertEquals(true, chunked.json().get("chunked"));
            for (String path : List.of("/204", "/404", "/410", "/500", "/array", "/string", "/text", "/empty", "/encoded")) {
                assertThrows(DocumentFetchException.class, () -> fetcher.fetch(server.url(path)), path);
            }
        }
    }

    private static String jsonOfSize(int size) {
        String prefix = "{\"padding\":\"";
        String suffix = "\"}";
        return prefix + "a".repeat(size - prefix.length() - suffix.length()) + suffix;
    }
}
