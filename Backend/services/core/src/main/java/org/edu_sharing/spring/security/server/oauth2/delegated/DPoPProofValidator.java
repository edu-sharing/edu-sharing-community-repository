package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.springframework.security.oauth2.jwt.Jwt;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Validates a DPoP proof (RFC 9449) on the resource side and at the token endpoint.
 * <p>
 * It is custom because the validation of Spring ({@code DPoPProofJwtDecoderFactory}) compares {@code htu} with the raw request url, which does
 * not hold behind a proxy or with several domains, and keeps its {@code jti} cache in the local memory, which does not hold across nodes.
 * <p>
 * What is checked: exactly the proof structure ({@code typ=dpop+jwt}, an asymmetric {@code alg} with a public {@code jwk} in the header, no
 * {@code crit}), the signature, {@code htm} (the request method), {@code htu} (a trusted host of the home application, and the path of the request,
 * query and fragment ignored), {@code iat} within {@link #MAX_AGE}, {@code ath} (the hash of the access token, if there is one), the server nonce
 * (if required), optionally that the key is the one the access token is bound to, and finally the single use of {@code jti}.
 */
public class DPoPProofValidator {

    public static final String TYP = "dpop+jwt";
    public static final Duration MAX_AGE = Duration.ofSeconds(60);
    public static final Duration MAX_FUTURE_SKEW = Duration.ofSeconds(5);
    public static final String REPLAY_NAMESPACE = "dpop";

    private static final Set<JWSAlgorithm> ALLOWED_ALGORITHMS = Set.of(
            JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512,
            JWSAlgorithm.PS256, JWSAlgorithm.PS384, JWSAlgorithm.PS512,
            JWSAlgorithm.ES256, JWSAlgorithm.ES384, JWSAlgorithm.ES512);
    private static final int MIN_RSA_BITS = 2048;

    /**
     * @param jkt   the RFC 7638 thumbprint of the key of the proof
     * @param proof the verified proof, with the {@code jwk} header Spring reads to bind a token to the key
     */
    public record Result(String jkt, Jwt proof) {
    }

    private final ReplayStore replayStore;
    private final Supplier<ApplicationInfo> homeRepository;
    private final DPoPNonceService nonceService;
    private final LongSupplier epochSeconds;

    public DPoPProofValidator(ReplayStore replayStore, Supplier<ApplicationInfo> homeRepository, DPoPNonceService nonceService) {
        this(replayStore, homeRepository, nonceService, () -> System.currentTimeMillis() / 1000);
    }

    public DPoPProofValidator(ReplayStore replayStore, Supplier<ApplicationInfo> homeRepository, DPoPNonceService nonceService,
                              LongSupplier epochSeconds) {
        this.replayStore = replayStore;
        this.homeRepository = homeRepository;
        this.nonceService = nonceService;
        this.epochSeconds = epochSeconds;
    }

    /** The nonce a client has to put into its next proof. */
    public String currentNonce() {
        return nonceService.currentNonce();
    }

    /**
     * @param proof        the value of the {@code DPoP} header
     * @param method       the method of the request
     * @param requestPath  the raw path of the request (as of {@code getRequestURI()}), which the {@code htu} must name
     * @param accessToken  the access token presented with the proof; then the proof must carry its hash. Null at the token endpoint.
     * @param requireNonce whether the proof must carry the nonce of this server (resource side). Never at the token endpoint.
     * @param expectedJkt  the thumbprint the key of the proof must have ({@code cnf.jkt} of the access token); null for no such check
     * @throws DPoPProofException the proof is not accepted; with {@link DPoPProofException#USE_DPOP_NONCE} if only the nonce is missing or old
     */
    public Result validate(String proof, String method, String requestPath, String accessToken, boolean requireNonce, String expectedJkt)
            throws DPoPProofException {
        SignedJWT jwt = parse(proof);
        JWSHeader header = jwt.getHeader();
        JWTClaimsSet claims = claims(jwt);
        JWK jwk = checkHeader(header);
        verifySignature(jwt, jwk);

        String jti = claims.getJWTID();
        if (StringUtils.isBlank(jti)) {
            throw invalid("jti is missing");
        }
        if (!StringUtils.equals(method, stringClaim(claims, "htm"))) {
            throw invalid("htm does not match the method of the request");
        }
        checkHtu(stringClaim(claims, "htu"), requestPath);
        checkIssuedAt(claims);
        if (accessToken != null && !StringUtils.equals(sha256(accessToken), stringClaim(claims, "ath"))) {
            throw invalid("ath does not match the access token");
        }

        String jkt;
        try {
            jkt = jwk.computeThumbprint().toString();
        } catch (JOSEException e) {
            throw invalid("the key cannot be identified");
        }
        if (expectedJkt != null && !MessageDigest.isEqual(expectedJkt.getBytes(StandardCharsets.UTF_8), jkt.getBytes(StandardCharsets.UTF_8))) {
            throw invalid("the key of the proof is not the key the access token is bound to");
        }
        if (requireNonce && !nonceService.isValid(stringClaim(claims, "nonce"))) {
            throw new DPoPProofException(DPoPProofException.USE_DPOP_NONCE, "the nonce is missing or not current");
        }
        // last: a proof that is rejected for another reason must not use up its jti. The thumbprint belongs to the id, so that nobody can use
        // up the jti of another key.
        if (!replayStore.markUsed(REPLAY_NAMESPACE, jkt + ":" + jti, MAX_AGE.plus(MAX_FUTURE_SKEW).plusSeconds(1))) {
            throw invalid("the proof was already used");
        }
        return new Result(jkt, Jwt.withTokenValue(proof)
                .headers(h -> h.putAll(header.toJSONObject()))
                .claims(c -> {
                    c.putAll(claims.toJSONObject());
                    // Jwt wants its timestamps as Instant
                    c.put("iat", Instant.ofEpochSecond(claims.getIssueTime().getTime() / 1000));
                })
                .build());
    }

    private static SignedJWT parse(String proof) throws DPoPProofException {
        if (StringUtils.isBlank(proof)) {
            throw invalid("the proof is missing");
        }
        try {
            return SignedJWT.parse(proof);
        } catch (ParseException e) {
            throw invalid("the proof is not a JWS");
        }
    }

    private static JWTClaimsSet claims(SignedJWT jwt) throws DPoPProofException {
        try {
            return jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw invalid("the claims of the proof cannot be read");
        }
    }

    private static JWK checkHeader(JWSHeader header) throws DPoPProofException {
        if (header.getType() == null || !new JOSEObjectType(TYP).equals(header.getType())) {
            throw invalid("typ must be " + TYP);
        }
        if (!ALLOWED_ALGORITHMS.contains(header.getAlgorithm())) {
            throw invalid("the algorithm " + header.getAlgorithm() + " is not accepted");
        }
        if (header.getCriticalParams() != null && !header.getCriticalParams().isEmpty()) {
            throw invalid("crit is not supported");
        }
        JWK jwk = header.getJWK();
        if (jwk == null) {
            throw invalid("the jwk header is missing");
        }
        if (jwk.isPrivate()) {
            throw invalid("the jwk header must be a public key");
        }
        if (!(jwk instanceof RSAKey) && !(jwk instanceof ECKey)) {
            throw invalid("the key type of the jwk header is not accepted");
        }
        if (jwk instanceof RSAKey rsa && rsa.getModulus().decode().length * 8 < MIN_RSA_BITS) {
            throw invalid("the RSA key is too short");
        }
        return jwk;
    }

    private static void verifySignature(SignedJWT jwt, JWK jwk) throws DPoPProofException {
        try {
            JWSVerifier verifier = new DefaultJWSVerifierFactory().createJWSVerifier(jwt.getHeader(),
                    jwk instanceof RSAKey rsa ? rsa.toPublicKey() : ((ECKey) jwk).toPublicKey());
            if (!jwt.verify(verifier)) {
                throw invalid("the signature is not valid");
            }
        } catch (JOSEException e) {
            throw invalid("the signature cannot be verified: " + e.getMessage());
        }
    }

    private void checkHtu(String htu, String requestPath) throws DPoPProofException {
        if (StringUtils.isBlank(htu)) {
            throw invalid("htu is missing");
        }
        URI uri;
        try {
            uri = new URI(htu);
        } catch (URISyntaxException e) {
            throw invalid("htu is not a URI");
        }
        if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
            throw invalid("htu must be a http(s) URI");
        }
        // Note: isTrustedHost also accepts "*" and internal IPs (needed for debugging/dev); a stricter check is still to be decided (EDUC-4).
        if (uri.getHost() == null || !homeRepository.get().isTrustedHost(uri.getHost())) {
            throw invalid("htu names a host that is not a host of this repository");
        }
        // The raw paths are compared: no decoding, so there is no second spelling of a path. Scheme, host and port are not compared with the request,
        // behind a proxy and with several domains the request does not tell them reliably.
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        if (!path.equals(requestPath)) {
            throw invalid("htu names another path than the one requested");
        }
    }

    private void checkIssuedAt(JWTClaimsSet claims) throws DPoPProofException {
        if (claims.getIssueTime() == null) {
            throw invalid("iat is missing");
        }
        long iat = claims.getIssueTime().getTime() / 1000;
        long now = epochSeconds.getAsLong();
        if (iat < now - MAX_AGE.toSeconds() || iat > now + MAX_FUTURE_SKEW.toSeconds()) {
            throw invalid("iat is not within the accepted window");
        }
    }

    private static String stringClaim(JWTClaimsSet claims, String name) {
        Object value = claims.getClaim(name);
        return value instanceof String s ? s : null;
    }

    /** base64url of the SHA-256 of the token, the value of {@code ath}. */
    public static String sha256(String accessToken) {
        try {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(MessageDigest.getInstance("SHA-256").digest(accessToken.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DPoPProofException invalid(String message) {
        return new DPoPProofException(DPoPProofException.INVALID_DPOP_PROOF, message);
    }
}
