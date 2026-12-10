package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.edu_sharing.repository.server.tools.security.ConnectorLaunchSigner;
import org.edu_sharing.repository.server.tools.security.HomeRepositorySigner;
import org.edu_sharing.repository.server.tools.security.SigningTestVector;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.edu_sharing.spring.security.server.oauth2.delegated.LaunchTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class LaunchTokenVerifierTest {

    private final HomeRepositorySigner signer = SigningTestVector.signer("SHA256withRSA");
    private final ReplayStore replayStore = new InMemoryReplayStore(() -> NOW * 1000);
    private final LaunchTokenVerifier underTest = new LaunchTokenVerifier(signer, replayStore, () -> NOW);

    private LaunchTokenException rejected(String token) {
        return assertThrows(LaunchTokenException.class, () -> underTest.verify(token, CLIENT));
    }

    @Test
    void acceptsAValidLaunchToken() throws Exception {
        // Arrange
        String token = launch();

        // Act
        LaunchTokenVerifier.Launch launch = underTest.verify(token, CLIENT);

        // Assert
        assertEquals("alice", launch.subject());
        assertEquals("node-1", launch.node());
        assertEquals(List.of("read", "write"), launch.actions());
    }

    @Test
    void acceptsATokenOfTheLaunchSignerOfTheRepository() throws Exception {
        // Arrange
        String token = new ConnectorLaunchSigner(signer).sign(CLIENT, "alice", "node-1", "tinymce", "text/plain", "de", false);

        // Act
        LaunchTokenVerifier.Launch launch = new LaunchTokenVerifier(signer, replayStore).verify(token, CLIENT);

        // Assert
        assertEquals(List.of("read"), launch.actions());
        assertEquals("node-1", launch.node());
    }

    @Test
    void recognizesALaunchTokenByItsTypeOnly() {
        // Arrange
        String launch = launch();
        String other = launch(spec -> spec.typ = "JWT");

        // Act
        boolean isLaunch = LaunchTokenVerifier.isLaunchToken(launch);
        boolean isOther = LaunchTokenVerifier.isLaunchToken(other);
        boolean isGarbage = LaunchTokenVerifier.isLaunchToken("not-a-jwt");

        // Assert
        assertTrue(isLaunch);
        assertFalse(isOther);
        assertFalse(isGarbage);
    }

    @Test
    void rejectsAWrongType() {
        // Arrange
        String token = launch(spec -> spec.typ = "JWT");

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("typ"));
    }

    @Test
    void rejectsAnAlgorithmThatIsNotAnRsaOne() {
        // Arrange
        String token = launch(spec -> spec.alg = JWSAlgorithm.PS256);

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("algorithm"));
    }

    @Test
    void rejectsASignatureOfAnotherKey() throws Exception {
        // Arrange
        String token = launch(spec -> {
            try {
                spec.key = new RSAKeyGenerator(2048).generate().toRSAPrivateKey();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("signature"));
    }

    @Test
    void rejectsAKidThatIsNotTheKeyOfTheRepository() {
        // Arrange
        String token = launch(spec -> spec.kid = "another-key");

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("kid"));
    }

    @Test
    void rejectsAWrongIssuer() {
        // Arrange
        String token = launch(spec -> spec.claims.issuer("another-repository"));

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("iss"));
    }

    @Test
    void rejectsATokenForAnotherClient() {
        // Arrange
        String token = launch(spec -> spec.claims.audience("another-connector"));

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("aud"));
    }

    @Test
    void rejectsAnExpiredTokenButAllowsASmallSkew() throws Exception {
        // Arrange
        String expired = launch(spec -> spec.claims.issueTime(new Date((NOW - 200) * 1000)).expirationTime(new Date((NOW - 140) * 1000)));
        String justExpired = launch(spec -> spec.claims.issueTime(new Date((NOW - 80) * 1000)).expirationTime(new Date((NOW - 20) * 1000)));

        // Act
        LaunchTokenException e = rejected(expired);
        LaunchTokenVerifier.Launch skewed = underTest.verify(justExpired, CLIENT);

        // Assert
        assertTrue(e.getMessage().contains("expired"));
        assertNotNull(skewed);
    }

    @Test
    void rejectsATokenFromTheFutureAndOneThatLivesTooLong() {
        // Arrange
        String future = launch(spec -> spec.claims.issueTime(new Date((NOW + 100) * 1000)).expirationTime(new Date((NOW + 160) * 1000)));
        String long_ = launch(spec -> spec.claims.expirationTime(new Date((NOW + 3600) * 1000)));

        // Act
        LaunchTokenException futureError = rejected(future);
        LaunchTokenException longError = rejected(long_);

        // Assert
        assertTrue(futureError.getMessage().contains("iat"));
        assertTrue(longError.getMessage().contains("too long"));
    }

    @Test
    void rejectsAReplayedJti() throws Exception {
        // Arrange
        String token = launch();
        underTest.verify(token, CLIENT);

        // Act
        LaunchTokenException e = rejected(token);

        // Assert
        assertTrue(e.getMessage().contains("already used"));
    }

    @Test
    void doesNotUseUpTheJtiOfATokenThatIsRejectedForAnotherReason() throws Exception {
        // Arrange
        String token = launch();
        rejected(token.substring(0, token.length() - 3) + "AAA");

        // Act
        LaunchTokenVerifier.Launch launch = underTest.verify(token, CLIENT);

        // Assert
        assertNotNull(launch);
    }

    @Test
    void rejectsMissingOrUnknownClaims() {
        // Arrange
        String noNode = launch(spec -> spec.claims.claim("node", null));
        String noActions = launch(spec -> spec.claims.claim("actions", List.of()));
        String unknownAction = launch(spec -> spec.claims.claim("actions", List.of("read", "delete")));
        String noRead = launch(spec -> spec.claims.claim("actions", List.of("write")));
        String noJti = launch(spec -> spec.claims.jwtID(null));

        // Act
        LaunchTokenException noNodeError = rejected(noNode);
        LaunchTokenException noActionsError = rejected(noActions);
        LaunchTokenException unknownError = rejected(unknownAction);
        LaunchTokenException noReadError = rejected(noRead);
        LaunchTokenException noJtiError = rejected(noJti);

        // Assert
        assertNotNull(noNodeError);
        assertNotNull(noActionsError);
        assertNotNull(unknownError);
        assertNotNull(noReadError);
        assertTrue(noJtiError.getMessage().contains("jti"));
    }
}
