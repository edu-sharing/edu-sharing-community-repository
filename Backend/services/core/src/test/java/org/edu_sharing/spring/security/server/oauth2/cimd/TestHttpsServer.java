package org.edu_sharing.spring.security.server.oauth2.cimd;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.X509Extensions;
import org.bouncycastle.x509.X509V3CertificateGenerator;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIMatcher;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.StandardConstants;
import javax.net.ssl.TrustManagerFactory;
import javax.security.auth.x500.X500Principal;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A local https server with a self-signed certificate for {@value #HOST}, for the tests of the fetcher and of what builds on it. The host
 * name is no real one: the tests resolve it to the loopback address through an injected resolver.
 */
final class TestHttpsServer implements AutoCloseable {

    static final String HOST = "client.example.org";

    /** What the server received. */
    record Request(String method, String path, Map<String, List<String>> headers) {
        String header(String name) {
            List<String> values = headers.get(name);
            return values == null || values.isEmpty() ? null : values.get(0);
        }
    }

    private static volatile SSLContext sharedContext;
    private static volatile KeyStore sharedKeyStore;

    private final HttpsServer server;
    private final SSLContext clientContext;
    private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<String> serverNames = new CopyOnWriteArrayList<>();

    TestHttpsServer() throws Exception {
        initKeys();
        SSLContext serverContext = sharedContext;
        this.clientContext = clientContext();
        server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters parameters = serverContext.getDefaultSSLParameters();
                parameters.setSNIMatchers(List.of(new SNIMatcher(StandardConstants.SNI_HOST_NAME) {
                    @Override
                    public boolean matches(SNIServerName serverName) {
                        serverNames.add(((SNIHostName) serverName).getAsciiName());
                        return true;
                    }
                }));
                params.setSSLParameters(parameters);
            }
        });
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "test-https-server");
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
    }

    private static synchronized void initKeys() throws Exception {
        if (sharedContext != null) {
            return;
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        X509V3CertificateGenerator certificate = new X509V3CertificateGenerator();
        certificate.setSerialNumber(BigInteger.valueOf(System.nanoTime()));
        certificate.setIssuerDN(new X500Principal("CN=" + HOST));
        certificate.setSubjectDN(new X500Principal("CN=" + HOST));
        certificate.setNotBefore(new Date(System.currentTimeMillis() - 60_000));
        certificate.setNotAfter(new Date(System.currentTimeMillis() + 24L * 3600 * 1000));
        certificate.setPublicKey(keys.getPublic());
        certificate.setSignatureAlgorithm("SHA256withRSA");
        certificate.addExtension(X509Extensions.SubjectAlternativeName, false,
                new GeneralNames(new GeneralName(GeneralName.dNSName, HOST)));
        X509Certificate cert = certificate.generate(keys.getPrivate());

        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("server", keys.getPrivate(), "changeit".toCharArray(), new java.security.cert.Certificate[]{cert});
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keyStore, "changeit".toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);

        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("server", cert);
        sharedKeyStore = trust;
        sharedContext = context;
    }

    private static SSLContext clientContext() throws Exception {
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(sharedKeyStore);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trustManagers.getTrustManagers(), null);
        return context;
    }

    int port() {
        return server.getAddress().getPort();
    }

    /** The url of a path on this server with the host name {@value #HOST}. */
    String url(String path) {
        return "https://" + HOST + ":" + port() + path;
    }

    SSLContext sslContext() {
        return clientContext;
    }

    int requestCount(String path) {
        AtomicInteger count = counts.get(path);
        return count == null ? 0 : count.get();
    }

    List<Request> requests() {
        return requests;
    }

    List<String> serverNames() {
        return serverNames;
    }

    /** Answers the path with the given handler; the request is recorded before it runs. */
    void on(String path, HttpHandler handler) {
        server.createContext(path, exchange -> {
            counts.computeIfAbsent(path, p -> new AtomicInteger()).incrementAndGet();
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(), Map.copyOf(exchange.getRequestHeaders())));
            handler.handle(exchange);
        });
    }

    /** Answers the path with a fixed status and body, and the given headers (name, value, name, value ...). */
    void respond(String path, int status, String body, String... headers) {
        on(path, exchange -> send(exchange, status, body, headers));
    }

    static void send(HttpExchange exchange, int status, String body, String... headers) throws IOException {
        for (int i = 0; i + 1 < headers.length; i += 2) {
            exchange.getResponseHeaders().add(headers[i], headers[i + 1]);
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    /** A fetcher that trusts this server, resolves every host to the loopback address and accepts it. */
    SafeDocumentFetcher fetcher(Clock clock) {
        return fetcher(clock, SafeDocumentFetcher.CONNECT_TIMEOUT, SafeDocumentFetcher.READ_TIMEOUT);
    }

    SafeDocumentFetcher fetcher(Clock clock, Duration connectTimeout, Duration readTimeout) {
        return new SafeDocumentFetcher(host -> new InetAddress[]{InetAddress.getLoopbackAddress()}, NO_PROXY, sslContext(), clock,
                connectTimeout, readTimeout, true);
    }

    static final ProxySelector NO_PROXY = new ProxySelector() {
        @Override
        public List<Proxy> select(URI uri) {
            return List.of(Proxy.NO_PROXY);
        }

        @Override
        public void connectFailed(URI uri, java.net.SocketAddress sa, IOException ioe) {
        }
    };

    @Override
    public void close() {
        server.stop(0);
    }
}
