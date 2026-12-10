package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.repository.server.tools.security.ConnectorLaunchSigner;
import org.edu_sharing.repository.server.tools.security.SigningTestVector;

import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Launch tokens for the tests, signed with the key of the test vector (the key of the home repository in the tests).
 */
final class LaunchTestSupport {

    static final String CLIENT = "connector-1";
    static final long NOW = DPoPTestSupport.NOW;

    private LaunchTestSupport() {
    }

    /** What the test changes about an otherwise valid launch token. */
    static final class Spec {
        String typ = ConnectorLaunchSigner.TYP;
        JWSAlgorithm alg = JWSAlgorithm.RS256;
        String kid = SigningTestVector.KID;
        PrivateKey key = testKey();
        final JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(SigningTestVector.APP_ID)
                .audience(CLIENT)
                .subject("alice")
                .issueTime(new Date(NOW * 1000))
                .expirationTime(new Date((NOW + 60) * 1000))
                .jwtID(UUID.randomUUID().toString())
                .claim("node", "node-1")
                .claim("actions", List.of("read", "write"));
    }

    static String launch(Consumer<Spec> change) {
        Spec spec = new Spec();
        change.accept(spec);
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(spec.alg).type(spec.typ == null ? null : new JOSEObjectType(spec.typ))
                    .keyID(spec.kid).build(), spec.claims.build());
            jwt.sign(new RSASSASigner(spec.key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    static String launch() {
        return launch(spec -> {
        });
    }

    static PrivateKey testKey() {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(SigningTestVector.PRIVATE_KEY)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
