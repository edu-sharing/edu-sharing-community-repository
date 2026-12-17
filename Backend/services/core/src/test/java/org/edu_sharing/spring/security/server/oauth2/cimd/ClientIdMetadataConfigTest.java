package org.edu_sharing.spring.security.server.oauth2.cimd;

import ch.qos.logback.classic.Level;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigBeanFactory;
import com.typesafe.config.ConfigFactory;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2Config;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientIdMetadataConfigTest {

    private static final String ISSUER = "https://repository.example.org/edu-sharing";
    private static final String REST_AUDIENCE = ISSUER + "/rest";
    private static final String CLIENT_ID = "https://client.example.org/oauth/client.json";

    private static OAuth2Config.Entry entry(String clientId, List<String> resources, List<String> scopes) {
        OAuth2Config.Entry entry = new OAuth2Config.Entry();
        entry.setClientId(clientId);
        entry.setResources(resources);
        entry.setScopes(scopes);
        return entry;
    }

    private static OAuth2Config.Entry valid(String clientId) {
        return entry(clientId, List.of("https://mcp.example.org/mcp"), List.of("mcp"));
    }

    @Test
    @DisplayName("F-005 AC-1 registers each entry as one exact allowed client")
    void registersEachEntryAsOneExactAllowedClient() {
        // Arrange
        OAuth2Config.Entry first = entry(CLIENT_ID, List.of("https://mcp-a.example.org/mcp"), List.of("read"));
        OAuth2Config.Entry second = entry("https://other.example.org/client.json", List.of("https://mcp-b.example.org/mcp", "https://mcp-c.example.org/mcp"),
                List.of("read", "write"));

        // Act
        ClientIdMetadataConfig config = ClientIdMetadataConfig.of(List.of(first, second), ISSUER, REST_AUDIENCE);

        // Assert
        assertEquals(2, config.clients().size());
        ClientIdMetadataConfig.AllowedClient allowedFirst = config.findByClientId(CLIENT_ID).orElseThrow();
        assertEquals(List.of("https://mcp-a.example.org/mcp"), allowedFirst.resources());
        assertEquals(List.of("read"), allowedFirst.scopes());
        ClientIdMetadataConfig.AllowedClient allowedSecond = config.findByClientId("https://other.example.org/client.json").orElseThrow();
        assertEquals(List.of("https://mcp-b.example.org/mcp", "https://mcp-c.example.org/mcp"), allowedSecond.resources());
        assertEquals(List.of("read", "write"), allowedSecond.scopes());
        // exact, no prefix, no pattern, no other spelling
        for (String other : List.of(CLIENT_ID + "2", CLIENT_ID + "/", CLIENT_ID + "?x=1", "https://client.example.org/oauth/*", "https://client.example.org/oauth/",
                "https://client.example.org", "HTTPS://client.example.org/oauth/client.json", "https://CLIENT.example.org/oauth/client.json", "", " " + CLIENT_ID)) {
            assertTrue(config.findByClientId(other).isEmpty(), other);
        }
        assertTrue(config.findByClientId(null).isEmpty());
        assertEquals(allowedFirst, config.findById(ClientIdMetadataRegisteredClientMapper.idOf(CLIENT_ID)).orElseThrow());
    }

    @Test
    @DisplayName("F-005 AC-2 rejects an invalid entry and keeps the others")
    void rejectsAnInvalidEntryAndKeepsTheOthers() {
        // Arrange
        List<OAuth2Config.Entry> invalid = new ArrayList<>(List.of(
                valid("http://client.example.org/client.json"),
                valid("client.example.org/client.json"),
                valid("ftp://client.example.org/client.json"),
                valid("https://client.example.org"),
                valid("https://client.example.org/client.json#fragment"),
                valid("https://user:pw@client.example.org/client.json"),
                valid("https://client.example.org/a/../client.json"),
                valid("https://client.example.org/a/./client.json"),
                valid("https://client.example.org/a/%2e%2e/client.json"),
                valid(ISSUER),
                valid(""),
                valid(null),
                entry("https://res1.example.org/c.json", List.of(), List.of("mcp")),
                entry("https://res2.example.org/c.json", null, List.of("mcp")),
                entry("https://res3.example.org/c.json", List.of("ftp://mcp.example.org/mcp"), List.of("mcp")),
                entry("https://res4.example.org/c.json", List.of("mcp.example.org/mcp"), List.of("mcp")),
                entry("https://res5.example.org/c.json", List.of("https://mcp.example.org/mcp#fragment"), List.of("mcp")),
                entry("https://res6.example.org/c.json", List.of("https://mcp.example.org/mcp", REST_AUDIENCE), List.of("mcp")),
                entry("https://scope1.example.org/c.json", List.of("https://mcp.example.org/mcp"), List.of()),
                entry("https://scope2.example.org/c.json", List.of("https://mcp.example.org/mcp"), null)));
        invalid.add(null);
        List<OAuth2Config.Entry> entries = new ArrayList<>(invalid);
        entries.add(1, valid(CLIENT_ID));
        entries.add(valid(CLIENT_ID));
        entries.add(valid("https://second.example.org/client.json"));

        // Act
        ClientIdMetadataConfig config;
        try (LogCapture log = new LogCapture(ClientIdMetadataConfig.class)) {
            config = ClientIdMetadataConfig.of(entries, ISSUER, REST_AUDIENCE);

            // Assert
            assertEquals(invalid.size() + 1, log.messages(Level.ERROR).size(), "each invalid entry and the second occurrence is logged as error");
        }
        assertEquals(List.of(CLIENT_ID, "https://second.example.org/client.json"),
                config.clients().stream().map(ClientIdMetadataConfig.AllowedClient::clientId).toList());
        assertTrue(config.isEnabled());
    }

    @Test
    @DisplayName("F-005 AC-3 an empty list switches the feature off")
    void anEmptyListSwitchesTheFeatureOff() throws Exception {
        // Arrange
        SafeDocumentFetcher fetcher = Mockito.mock(SafeDocumentFetcher.class);
        ClientIdMetadataDocumentStore store = new ClientIdMetadataDocumentStore(fetcher, new ClientIdMetadataDocumentValidator(new TestClock()),
                Mockito.mock(JdbcTemplate.class), new TestClock(), Duration.ofDays(7), new ConcurrentMapCacheManager());
        Config reference = ConfigFactory.parseResources(ClientIdMetadataConfigTest.class.getClassLoader(), "edu-sharing.reference.conf").resolve();
        OAuth2Config defaults = ConfigBeanFactory.create(reference.getConfig("security.authentication.oauth2"), OAuth2Config.class);

        // Act
        ClientIdMetadataConfig empty = ClientIdMetadataConfig.of(List.of(), ISSUER, REST_AUDIENCE);
        ClientIdMetadataConfig missing = ClientIdMetadataConfig.of(null, ISSUER, REST_AUDIENCE);
        ClientIdMetadataConfig fromReference = ClientIdMetadataConfig.of(defaults.getClientIdMetadataDocuments().getEntries(), ISSUER, REST_AUDIENCE);
        ClientIdMetadataRegisteredClientRepository repository = new ClientIdMetadataRegisteredClientRepository(empty, store);

        // Assert
        assertFalse(empty.isEnabled());
        assertFalse(missing.isEnabled());
        assertFalse(fromReference.isEnabled(), "the reference configuration allows no client");
        assertEquals(Duration.ofDays(30), defaults.getClientIdMetadataDocuments().getRefreshTokenMaxAge());
        assertEquals(Duration.ofDays(7), defaults.getClientIdMetadataDocuments().getStaleMaxAge());
        assertNull(repository.findByClientId(CLIENT_ID));
        assertNull(repository.findById(ClientIdMetadataRegisteredClientMapper.idOf(CLIENT_ID)));
        Mockito.verifyNoInteractions(fetcher);
    }

    @Test
    @DisplayName("F-005 AC-4 reads entries from the environment variables")
    void readsEntriesFromTheEnvironmentVariables() throws Exception {
        // Arrange
        String claudeCode = "{\"clientId\":\"https://claude.ai/oauth/claude-code-client-metadata\",\"resources\":[\"https://mcp.example.org/mcp\"],\"scopes\":[\"mcp\"]}";
        String chatGpt = "{\"clientId\":\"https://chatgpt.com/oauth/client.json\",\"resources\":[\"https://mcp.example.org/mcp\"],\"scopes\":[\"mcp\",\"mcp:write\"]}";

        // Act
        ScriptResult result = runEntrypointFunction(Map.of(
                "REPOSITORY_SERVICE_OAUTH2_CIMD_CHATGPT", chatGpt,
                "REPOSITORY_SERVICE_OAUTH2_CIMD_CLAUDECODE", claudeCode,
                "REPOSITORY_SERVICE_OAUTH2_CIMD_EMPTY", ""));

        // Assert
        assertEquals(0, result.exitCode(), result.stderr());
        // the entry of the configuration file and the two of the environment
        Config config = ConfigFactory.parseString("""
                clients = []
                enabled = false
                clientIdMetadataDocuments.entries = [{clientId: "%s", resources: ["https://mcp.example.org/mcp"], scopes: ["mcp"]}]
                """.formatted(CLIENT_ID)
                + result.output().replace("security.authentication.oauth2.", "")).resolve();
        OAuth2Config oauth2 = ConfigBeanFactory.create(config, OAuth2Config.class);
        ClientIdMetadataConfig allowed = ClientIdMetadataConfig.of(oauth2.getClientIdMetadataDocuments().getEntries(), ISSUER, REST_AUDIENCE);
        assertEquals(3, allowed.clients().size(), "every variable adds one entry, in addition to the file");
        assertEquals(List.of("mcp", "mcp:write"), allowed.findByClientId("https://chatgpt.com/oauth/client.json").orElseThrow().scopes());
        assertEquals(List.of("mcp"), allowed.findByClientId("https://claude.ai/oauth/claude-code-client-metadata").orElseThrow().scopes());
        assertTrue(allowed.findByClientId(CLIENT_ID).isPresent());

        // the same client id in two variables, and a value that is no object, stop the start like they do for the clients
        ScriptResult twice = runEntrypointFunction(Map.of("REPOSITORY_SERVICE_OAUTH2_CIMD_A", claudeCode, "REPOSITORY_SERVICE_OAUTH2_CIMD_B", claudeCode));
        ScriptResult broken = runEntrypointFunction(Map.of("REPOSITORY_SERVICE_OAUTH2_CIMD_A", "[1,2]"));
        assertEquals(1, twice.exitCode());
        assertEquals(1, broken.exitCode());
        assertNotEquals("", broken.stderr());
    }

    private record ScriptResult(int exitCode, String output, String stderr) {
    }

    /** Runs write_oauth2_clients_block of the entrypoint of the service image against an empty file, with the given variables. */
    private static ScriptResult runEntrypointFunction(Map<String, String> variables) throws IOException, InterruptedException {
        Path entrypoint = findEntrypoint();
        Assumptions.assumeTrue(entrypoint != null, "the entrypoint of the service image is not in this checkout");
        Assumptions.assumeTrue(commandExists("jq") && commandExists("bash"), "bash and jq are needed");
        List<String> lines = Files.readAllLines(entrypoint, StandardCharsets.UTF_8);
        int start = lines.indexOf("write_oauth2_clients_block() {");
        int end = lines.subList(start, lines.size()).indexOf("}") + start;
        String script = "oauth2_begin='# BEGIN'; oauth2_end='# END'\n"
                + String.join("\n", lines.subList(start, end + 1)) + "\n"
                + "conf=\"$(mktemp)\"; write_oauth2_clients_block \"$conf\" && cat \"$conf\"\n";
        ProcessBuilder builder = new ProcessBuilder("bash", "-c", script);
        builder.environment().keySet().removeIf(name -> name.startsWith("REPOSITORY_SERVICE_OAUTH2_"));
        builder.environment().putAll(variables);
        Process process = builder.start();
        boolean finished = process.waitFor(30, TimeUnit.SECONDS);
        assertTrue(finished);
        return new ScriptResult(process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8),
                new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static Path findEntrypoint() throws IOException {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("deploy/docker/build/service/src/main/build/assets/entrypoint.sh");
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        return null;
    }

    private static boolean commandExists(String command) {
        return Stream.of(System.getenv("PATH").split(":")).anyMatch(path -> Files.isExecutable(Path.of(path, command)));
    }
}
