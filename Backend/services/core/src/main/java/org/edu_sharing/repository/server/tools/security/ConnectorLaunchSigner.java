package org.edu_sharing.repository.server.tools.security;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Signs the launch of a connector (EDUC-4): a short-lived JWS signed with the key of this repository ({@link HomeRepositorySigner}) which the
 * connector verifies with the public key of the registration of this repository. It replaces the AES/RSA payload ({@code e}/{@code k}) of the
 * legacy launch and carries neither a session id nor a ticket.
 * <ul>
 *   <li>JOSE header: {@code alg}, {@code typ} = {@link #TYP}, {@code kid} (see {@link HomeRepositorySigner#signJws}).</li>
 *   <li>Claims: {@code iss} (app id of this repository), {@code aud} (app id of the connector), {@code sub} (user name), {@code iat},
 *       {@code exp} ({@link #LIFETIME_SECONDS} later), {@code jti} (random UUID), {@code node}, {@code tool}, {@code mimetype}, {@code lang},
 *       {@code actions} ({@code ["read"]} or {@code ["read","write"]}, depending on the write permission of the user only).</li>
 * </ul>
 */
@Component
public class ConnectorLaunchSigner {

    public static final String TYP = "edu-connector-launch+jwt";
    public static final long LIFETIME_SECONDS = 60;
    public static final String ACT_READ = "read";
    public static final String ACT_WRITE = "write";

    private final HomeRepositorySigner signer;

    public ConnectorLaunchSigner(HomeRepositorySigner signer) {
        this.signer = signer;
    }

    /**
     * Signs now, with a new {@code jti}.
     *
     * @param audience the app id of the connector
     * @param user     the user name of the person who launches
     * @param tool     may be null, then the claim is left out
     * @param mimetype may be null, then the claim is left out
     * @param language may be null, then the claim is left out
     * @param write    whether the user may write the node
     * @return the compact JWS to be posted to the connector
     * @throws HomeRepositorySigner.SigningFailedException when this repository cannot sign
     */
    public String sign(String audience, String user, String node, String tool, String mimetype, String language, boolean write) {
        return sign(audience, user, node, tool, mimetype, language, write, Instant.now().getEpochSecond(), UUID.randomUUID().toString());
    }

    String sign(String audience, String user, String node, String tool, String mimetype, String language, boolean write,
                long issuedAtSeconds, String jti) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", signer.appId());
        claims.put("aud", audience);
        claims.put("sub", user);
        claims.put("iat", issuedAtSeconds);
        claims.put("exp", issuedAtSeconds + LIFETIME_SECONDS);
        claims.put("jti", jti);
        claims.put("node", node);
        if (tool != null) {
            claims.put("tool", tool);
        }
        if (mimetype != null) {
            claims.put("mimetype", mimetype);
        }
        if (language != null) {
            claims.put("lang", language);
        }
        claims.put("actions", write ? List.of(ACT_READ, ACT_WRITE) : List.of(ACT_READ));
        return signer.signJws(TYP, claims);
    }
}
