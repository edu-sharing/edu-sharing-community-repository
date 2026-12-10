package org.edu_sharing.repository.server.tools.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.util.Base64;

import static org.edu_sharing.repository.server.tools.security.SigningTestVector.*;
import static org.junit.jupiter.api.Assertions.*;

class ConnectorLaunchSignerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ConnectorLaunchSigner underTest = new ConnectorLaunchSigner(signer("SHA512withRSA"));

    private static JsonNode part(String jws, int index) throws Exception {
        return JSON.readTree(Base64.getUrlDecoder().decode(jws.split("\\.")[index]));
    }

    @Test
    void signsTheLaunchWithTheKeyOfTheRepositoryAndTheTypeOfALaunch() throws Exception {
        // Arrange
        // (the signer of the test vector)

        // Act
        String jws = underTest.sign("connector-1", "alice", "node-1", "tinymce", "text/plain", "de", true);

        // Assert
        String[] parts = jws.split("\\.");
        assertEquals(3, parts.length);
        JsonNode header = part(jws, 0);
        assertEquals("RS512", header.get("alg").asText());
        assertEquals("edu-connector-launch+jwt", header.get("typ").asText());
        assertEquals(KID, header.get("kid").asText());
        Signature verifier = Signature.getInstance("SHA512withRSA");
        verifier.initVerify(publicKey());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    @Test
    void carriesTheClaimsOfTheLaunchAndNoSessionOrTicket() throws Exception {
        // Arrange
        long before = System.currentTimeMillis() / 1000;

        // Act
        String jws = underTest.sign("connector-1", "alice", "node-1", "tinymce", "text/plain", "de", false);

        // Assert
        JsonNode claims = part(jws, 1);
        assertEquals(APP_ID, claims.get("iss").asText());
        assertEquals("connector-1", claims.get("aud").asText());
        assertEquals("alice", claims.get("sub").asText());
        assertEquals("node-1", claims.get("node").asText());
        assertEquals("tinymce", claims.get("tool").asText());
        assertEquals("text/plain", claims.get("mimetype").asText());
        assertEquals("de", claims.get("lang").asText());
        assertTrue(claims.get("iat").asLong() >= before);
        assertEquals(60, claims.get("exp").asLong() - claims.get("iat").asLong());
        assertDoesNotThrow(() -> java.util.UUID.fromString(claims.get("jti").asText()));
        assertFalse(claims.has("preferEdit"));
        assertFalse(claims.has("sessionId"));
        assertFalse(claims.has("ticket"));
    }

    @Test
    void actionsDependOnTheWritePermissionOnly() throws Exception {
        // Arrange
        // (none)

        // Act
        JsonNode readOnly = part(underTest.sign("c", "u", "n", "t", "m", "de", false), 1).get("actions");
        JsonNode writable = part(underTest.sign("c", "u", "n", "t", "m", "de", true), 1).get("actions");

        // Assert
        assertEquals("[\"read\"]", readOnly.toString());
        assertEquals("[\"read\",\"write\"]", writable.toString());
    }

    @Test
    void everyLaunchGetsANewJti() throws Exception {
        // Arrange
        String audience = "c";
        String user = "u";
        String node = "n";

        // Act
        String first = part(underTest.sign(audience, user, node, "t", "m", "de", false), 1).get("jti").asText();
        String second = part(underTest.sign(audience, user, node, "t", "m", "de", false), 1).get("jti").asText();

        // Assert
        assertNotEquals(first, second);
    }

    @Test
    void leavesOutClaimsThatAreUnknown() throws Exception {
        // Arrange
        String tool = null;
        String mimetype = null;
        String language = null;

        // Act
        JsonNode claims = part(underTest.sign("c", "u", "n", tool, mimetype, language, false), 1);

        // Assert
        assertFalse(claims.has("tool"));
        assertFalse(claims.has("mimetype"));
        assertFalse(claims.has("lang"));
    }
}
