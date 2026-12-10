package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.edu_sharing.spring.security.server.oauth2.delegated.DPoPTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class DPoPProofValidatorTest {

    private static final String PATH = "/edu-sharing/rest/x";
    private static final String TOKEN = "the-access-token";

    private final long[] now = {NOW};
    private final ECKey key = newKey();
    private ReplayStore replayStore;
    private DPoPNonceService nonceService;
    private DPoPProofValidator underTest;

    @BeforeEach
    void setUp() {
        replayStore = new InMemoryReplayStore(() -> now[0] * 1000);
        nonceService = new DPoPNonceService(new byte[]{1, 2, 3}, () -> now[0]);
        underTest = new DPoPProofValidator(replayStore, DPoPTestSupport::home, nonceService, () -> now[0]);
    }

    private String ath() {
        return DPoPProofValidator.sha256(TOKEN);
    }

    private DPoPProofException rejected(String proof, boolean requireNonce, String expectedJkt) {
        return assertThrows(DPoPProofException.class, () -> underTest.validate(proof, "POST", PATH, TOKEN, requireNonce, expectedJkt));
    }

    @Test
    void acceptsAValidProof() throws Exception {
        // Arrange
        String proof = valid(key).withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofValidator.Result result = underTest.validate(proof, "POST", PATH, TOKEN, true, key.computeThumbprint().toString());

        // Assert
        assertEquals(key.computeThumbprint().toString(), result.jkt());
        assertNotNull(result.proof().getHeaders().get("jwk"));
    }

    @Test
    void rejectsAKeyThatIsNotTheOneOfTheToken() {
        // Arrange
        String proof = valid(key).withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofException e = rejected(proof, true, "thumbprint-of-another-key");

        // Assert
        assertEquals(DPoPProofException.INVALID_DPOP_PROOF, e.getError());
    }

    @Test
    void rejectsAReplayedJti() throws Exception {
        // Arrange
        String proof = valid(key).withAth(ath()).withNonce(nonceService.currentNonce()).jws();
        underTest.validate(proof, "POST", PATH, TOKEN, true, null);

        // Act
        DPoPProofException e = rejected(proof, true, null);

        // Assert
        assertEquals(DPoPProofException.INVALID_DPOP_PROOF, e.getError());
        assertTrue(e.getMessage().contains("already used"));
    }

    @Test
    void rejectsAnotherMethod() {
        // Arrange
        String proof = valid(key).withHtm("GET").withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofException e = rejected(proof, true, null);

        // Assert
        assertTrue(e.getMessage().contains("htm"));
    }

    @Test
    void rejectsAForeignHost() {
        // Arrange
        String proof = valid(key).withHtu("https://evil.example.com" + PATH).withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofException e = rejected(proof, true, null);

        // Assert
        assertTrue(e.getMessage().contains("host"));
    }

    @Test
    void rejectsAnotherPath() {
        // Arrange
        String proof = valid(key).withHtu("https://" + HOST + "/edu-sharing/rest/other").withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofException e = rejected(proof, true, null);

        // Assert
        assertTrue(e.getMessage().contains("path"));
    }

    @Test
    void acceptsAHostAliasAndIgnoresQueryAndFragment() throws Exception {
        // Arrange
        String proof = valid(key).withHtu("http://" + ALIAS + ":8080" + PATH + "?a=b#frag").withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofValidator.Result result = underTest.validate(proof, "POST", PATH, TOKEN, true, null);

        // Assert
        assertNotNull(result);
    }

    @Test
    void rejectsAStaleProofAndOneFromTheFuture() {
        // Arrange
        String stale = valid(key).withIat(NOW - 61).withAth(ath()).withNonce(nonceService.currentNonce()).jws();
        String future = valid(key).withIat(NOW + 6).withAth(ath()).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofException staleError = rejected(stale, true, null);
        DPoPProofException futureError = rejected(future, true, null);

        // Assert
        assertTrue(staleError.getMessage().contains("iat"));
        assertTrue(futureError.getMessage().contains("iat"));
    }

    @Test
    void rejectsAnAthThatIsNotTheHashOfTheToken() {
        // Arrange
        String proof = valid(key).withAth(DPoPProofValidator.sha256("another-token")).withNonce(nonceService.currentNonce()).jws();
        String missing = valid(key).withNonce(nonceService.currentNonce()).jws();

        // Act
        DPoPProofException wrong = rejected(proof, true, null);
        DPoPProofException absent = rejected(missing, true, null);

        // Assert
        assertTrue(wrong.getMessage().contains("ath"));
        assertTrue(absent.getMessage().contains("ath"));
    }

    @Test
    void asksForTheNonceWhenItIsMissingOrNotCurrent() {
        // Arrange
        String missing = valid(key).withAth(ath()).jws();
        String invalid = valid(key).withAth(ath()).withNonce("not-the-nonce").jws();
        String old = valid(key).withAth(ath()).withNonce(oldNonce(2)).jws();

        // Act
        DPoPProofException missingError = rejected(missing, true, null);
        DPoPProofException invalidError = rejected(invalid, true, null);
        DPoPProofException oldError = rejected(old, true, null);

        // Assert
        assertEquals(DPoPProofException.USE_DPOP_NONCE, missingError.getError());
        assertEquals(DPoPProofException.USE_DPOP_NONCE, invalidError.getError());
        assertEquals(DPoPProofException.USE_DPOP_NONCE, oldError.getError());
    }

    @Test
    void acceptsTheNonceOfTheCurrentAndThePreviousWindow() throws Exception {
        // Arrange
        String current = valid(key).withAth(ath()).withNonce(oldNonce(0)).jws();
        String previous = valid(key).withAth(ath()).withNonce(oldNonce(1)).jws();

        // Act
        DPoPProofValidator.Result first = underTest.validate(current, "POST", PATH, TOKEN, true, null);
        DPoPProofValidator.Result second = underTest.validate(previous, "POST", PATH, TOKEN, true, null);

        // Assert
        assertNotNull(first);
        assertNotNull(second);
    }

    @Test
    void doesNotAskForANonceAtTheTokenEndpoint() throws Exception {
        // Arrange
        String proof = valid(key).jws();

        // Act
        DPoPProofValidator.Result result = underTest.validate(proof, "POST", PATH, null, false, null);

        // Assert
        assertNotNull(result);
    }

    @Test
    void rejectsAProofWithAWrongTypeAKeyedAlgorithmOrAPrivateKey() throws Exception {
        // Arrange
        String wrongTyp = valid(key).withTyp("JWT").withAth(ath()).withNonce(nonceService.currentNonce()).jws();
        SignedJWT hmac = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(new JOSEObjectType("dpop+jwt")).build(),
                new JWTClaimsSet.Builder().jwtID("j").claim("htm", "POST").claim("htu", "https://" + HOST + PATH).issueTime(new Date(NOW * 1000)).build());
        hmac.sign(new MACSigner(new byte[32]));
        // Nimbus refuses a private key in the header, so the token is put together by hand
        com.nimbusds.jose.util.Base64URL header = com.nimbusds.jose.util.Base64URL.encode(
                ("{\"alg\":\"ES256\",\"typ\":\"dpop+jwt\",\"jwk\":" + key.toJSONString() + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        com.nimbusds.jose.util.Base64URL payload = com.nimbusds.jose.util.Base64URL.encode(
                new JWTClaimsSet.Builder().jwtID("k").claim("htm", "POST").claim("htu", "https://" + HOST + PATH).issueTime(new Date(NOW * 1000)).build()
                        .toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        com.nimbusds.jose.util.Base64URL signature = new com.nimbusds.jose.crypto.ECDSASigner(key).sign(new JWSHeader(JWSAlgorithm.ES256),
                (header + "." + payload).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        String withPrivateKey = header + "." + payload + "." + signature;

        // Act
        DPoPProofException typ = rejected(wrongTyp, true, null);
        DPoPProofException mac = rejected(hmac.serialize(), true, null);
        DPoPProofException priv = rejected(withPrivateKey, true, null);

        // Assert
        assertTrue(typ.getMessage().contains("typ"));
        assertNotNull(mac);
        assertEquals(DPoPProofException.INVALID_DPOP_PROOF, priv.getError());
    }

    @Test
    void rejectsATamperedSignature() {
        // Arrange
        String proof = valid(key).withAth(ath()).withNonce(nonceService.currentNonce()).jws();
        String[] parts = proof.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "." + (parts[2].startsWith("A") ? "B" : "A") + parts[2].substring(1);

        // Act
        DPoPProofException e = rejected(tampered, true, null);

        // Assert
        assertEquals(DPoPProofException.INVALID_DPOP_PROOF, e.getError());
    }

    /** The nonce of the window that is {@code windowsAgo} windows before now. */
    private String oldNonce(int windowsAgo) {
        long saved = now[0];
        now[0] = saved - windowsAgo * DPoPNonceService.WINDOW_SECONDS;
        String nonce = nonceService.currentNonce();
        now[0] = saved;
        return nonce;
    }
}
