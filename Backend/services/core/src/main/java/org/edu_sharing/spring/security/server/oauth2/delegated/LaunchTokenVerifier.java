package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.server.tools.security.ConnectorLaunchSigner;
import org.edu_sharing.repository.server.tools.security.HomeRepositorySigner;

import java.text.ParseException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Verifies the launch token of a connector ({@link ConnectorLaunchSigner}) that the connector exchanges for an access token (EDUC-5). The token
 * is signed with the key of this repository, so it is verified with the matching public key ({@link HomeRepositorySigner}).
 * <p>
 * Checked: {@code typ} ({@link ConnectorLaunchSigner#TYP}), {@code alg} (RS256, RS384, RS512), {@code kid} (the thumbprint of the key of this
 * repository), the signature, {@code iss} (the app id of this repository), {@code aud} (contains the client that presents the token), {@code
 * exp} / {@code iat} (with a small skew; a token that lives longer than {@link #MAX_LIFETIME} is refused), the claims {@code sub}, {@code node} and
 * {@code actions}, and finally that the {@code jti} is used for the first time.
 */
public class LaunchTokenVerifier {

    public static final Duration CLOCK_SKEW = Duration.ofSeconds(30);
    public static final Duration MAX_LIFETIME = Duration.ofMinutes(5);
    public static final String REPLAY_NAMESPACE = "launch";

    private static final Set<JWSAlgorithm> ALLOWED_ALGORITHMS = Set.of(JWSAlgorithm.RS256, JWSAlgorithm.RS384, JWSAlgorithm.RS512);
    private static final Set<String> KNOWN_ACTIONS = Set.of(ConnectorLaunchSigner.ACT_READ, ConnectorLaunchSigner.ACT_WRITE);

    /** The verified launch. */
    public record Launch(String subject, String node, List<String> actions, String jti) {
    }

    private final HomeRepositorySigner signer;
    private final ReplayStore replayStore;
    private final LongSupplier epochSeconds;

    public LaunchTokenVerifier(HomeRepositorySigner signer, ReplayStore replayStore) {
        this(signer, replayStore, () -> System.currentTimeMillis() / 1000);
    }

    public LaunchTokenVerifier(HomeRepositorySigner signer, ReplayStore replayStore, LongSupplier epochSeconds) {
        this.signer = signer;
        this.replayStore = replayStore;
        this.epochSeconds = epochSeconds;
    }

    /**
     * Whether the string is a JWS whose {@code typ} is the one of a launch token. Nothing else is looked at: the token exchange uses this to leave
     * every other subject token to the default handling of Spring.
     */
    public static boolean isLaunchToken(String token) {
        try {
            return token != null && new JOSEObjectType(ConnectorLaunchSigner.TYP).equals(SignedJWT.parse(token).getHeader().getType());
        } catch (ParseException e) {
            return false;
        }
    }

    /**
     * @param clientId the client that presents the token; the token must be meant for it
     */
    public Launch verify(String token, String clientId) throws LaunchTokenException {
        SignedJWT jwt;
        JWTClaimsSet claims;
        try {
            jwt = SignedJWT.parse(token);
            claims = jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new LaunchTokenException("the launch token is not a JWS");
        }
        if (!new JOSEObjectType(ConnectorLaunchSigner.TYP).equals(jwt.getHeader().getType())) {
            throw new LaunchTokenException("typ is not " + ConnectorLaunchSigner.TYP);
        }
        if (!ALLOWED_ALGORITHMS.contains(jwt.getHeader().getAlgorithm())) {
            throw new LaunchTokenException("the algorithm " + jwt.getHeader().getAlgorithm() + " is not accepted");
        }
        verifySignature(jwt);

        if (!StringUtils.equals(signer.appId(), claims.getIssuer())) {
            throw new LaunchTokenException("iss is not this repository");
        }
        if (claims.getAudience() == null || !claims.getAudience().contains(clientId)) {
            throw new LaunchTokenException("aud does not contain the client");
        }
        long now = epochSeconds.getAsLong();
        if (claims.getExpirationTime() == null || claims.getIssueTime() == null) {
            throw new LaunchTokenException("exp and iat are required");
        }
        long exp = claims.getExpirationTime().getTime() / 1000;
        long iat = claims.getIssueTime().getTime() / 1000;
        if (exp + CLOCK_SKEW.toSeconds() < now) {
            throw new LaunchTokenException("the launch token is expired");
        }
        if (iat - CLOCK_SKEW.toSeconds() > now) {
            throw new LaunchTokenException("iat is in the future");
        }
        if (exp - iat > MAX_LIFETIME.toSeconds()) {
            throw new LaunchTokenException("the launch token lives too long");
        }
        String node = stringClaim(claims, "node");
        List<String> actions = actions(claims);
        if (StringUtils.isBlank(claims.getSubject()) || StringUtils.isBlank(node) || actions.isEmpty()
                || !KNOWN_ACTIONS.containsAll(actions) || !actions.contains(ConnectorLaunchSigner.ACT_READ)) {
            throw new LaunchTokenException("sub, node and actions are required");
        }
        String jti = claims.getJWTID();
        if (StringUtils.isBlank(jti)) {
            throw new LaunchTokenException("jti is required");
        }
        // last: a token that is refused for another reason does not use up its jti
        Duration ttl = Duration.ofSeconds(Math.max(exp + CLOCK_SKEW.toSeconds() - now, 1));
        if (!replayStore.markUsed(REPLAY_NAMESPACE, jti, ttl)) {
            throw new LaunchTokenException("the launch token was already used");
        }
        return new Launch(claims.getSubject(), node, actions, jti);
    }

    private void verifySignature(SignedJWT jwt) throws LaunchTokenException {
        try {
            if (!StringUtils.equals(signer.jwkThumbprint(), jwt.getHeader().getKeyID())) {
                throw new LaunchTokenException("kid is not the key of this repository");
            }
            if (!jwt.verify(new RSASSAVerifier(signer.publicKey()))) {
                throw new LaunchTokenException("the signature is not valid");
            }
        } catch (JOSEException | HomeRepositorySigner.SigningFailedException e) {
            throw new LaunchTokenException("the signature cannot be verified: " + e.getMessage());
        }
    }

    private static String stringClaim(JWTClaimsSet claims, String name) {
        return claims.getClaim(name) instanceof String s ? s : null;
    }

    private static List<String> actions(JWTClaimsSet claims) {
        try {
            List<String> actions = claims.getStringListClaim("actions");
            return actions == null ? List.of() : actions;
        } catch (ParseException e) {
            return List.of();
        }
    }
}
