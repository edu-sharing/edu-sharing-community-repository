package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.mockito.Mockito;

import java.util.Date;
import java.util.UUID;

import static org.mockito.Mockito.when;

/**
 * Builds DPoP proofs for the tests and the home application they are checked against.
 */
final class DPoPTestSupport {

    static final String HOST = "repo.example.org";
    static final String ALIAS = "alias.example.org";
    static final long NOW = 1_800_000_000L;

    private DPoPTestSupport() {
    }

    static ECKey newKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A home application whose host is {@link #HOST} and which has {@link #ALIAS} as an alias. */
    static ApplicationInfo home() {
        ApplicationInfo home = Mockito.mock(ApplicationInfo.class, Mockito.CALLS_REAL_METHODS);
        when(home.getDomain()).thenReturn(HOST);
        when(home.getHostAliases()).thenReturn(ALIAS + ", 10.0.0.1");
        when(home.getAppId()).thenReturn("repo-app-1");
        return home;
    }

    /** Describes a proof; start from {@link #valid} and change what the test is about. */
    record Proof(ECKey key, String typ, String htm, String htu, Long iat, String jti, String ath, String nonce) {
        Proof withKey(ECKey k) {
            return new Proof(k, typ, htm, htu, iat, jti, ath, nonce);
        }

        Proof withHtm(String v) {
            return new Proof(key, typ, v, htu, iat, jti, ath, nonce);
        }

        Proof withHtu(String v) {
            return new Proof(key, typ, htm, v, iat, jti, ath, nonce);
        }

        Proof withIat(Long v) {
            return new Proof(key, typ, htm, htu, v, jti, ath, nonce);
        }

        Proof withJti(String v) {
            return new Proof(key, typ, htm, htu, iat, v, ath, nonce);
        }

        Proof withAth(String v) {
            return new Proof(key, typ, htm, htu, iat, jti, v, nonce);
        }

        Proof withNonce(String v) {
            return new Proof(key, typ, htm, htu, iat, jti, ath, v);
        }

        Proof withTyp(String v) {
            return new Proof(key, v, htm, htu, iat, jti, ath, nonce);
        }

        String jws() {
            try {
                JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256).type(typ == null ? null : new JOSEObjectType(typ))
                        .jwk(key.toPublicJWK()).build();
                JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().jwtID(jti);
                if (htm != null) {
                    claims.claim("htm", htm);
                }
                if (htu != null) {
                    claims.claim("htu", htu);
                }
                if (iat != null) {
                    claims.issueTime(new Date(iat * 1000));
                }
                if (ath != null) {
                    claims.claim("ath", ath);
                }
                if (nonce != null) {
                    claims.claim("nonce", nonce);
                }
                SignedJWT jwt = new SignedJWT(header, claims.build());
                jwt.sign(new ECDSASigner(key));
                return jwt.serialize();
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** A proof that is valid at {@link #NOW} for a POST to {@code /edu-sharing/rest/x}, without ath and nonce. */
    static Proof valid(ECKey key) {
        return new Proof(key, "dpop+jwt", "POST", "https://" + HOST + "/edu-sharing/rest/x", NOW,
                UUID.randomUUID().toString(), null, null);
    }
}
