package org.edu_sharing.spring.security.server.oauth2.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.RSAKey;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.text.ParseException;
import java.util.Base64;

/**
 * Loads the shared signing key of the authorization server ({@code security.authentication.oauth2.signingKey}): a file, mounted as a secret, with
 * either a PEM (PKCS#8 RSA private key, {@code -----BEGIN PRIVATE KEY-----}) or a JWK (JSON, RSA private key).
 * <p>
 * The key id is the {@code kid} of the JWK if it has one, otherwise the RFC 7638 thumbprint of the public key.
 */
public final class SigningKeyLoader {

    private static final String PEM_BEGIN = "-----BEGIN PRIVATE KEY-----";
    private static final String PEM_END = "-----END PRIVATE KEY-----";

    private SigningKeyLoader() {
    }

    public static RSAKey load(Path file) {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new IllegalStateException("could not read the signing key " + file + ": " + e.getMessage(), e);
        }
        try {
            if (content.startsWith("{")) {
                return fromJwk(content);
            }
            if (content.contains("-----BEGIN")) {
                return fromPem(content);
            }
        } catch (GeneralSecurityException | ParseException | JOSEException | IllegalArgumentException e) {
            throw new IllegalStateException("the signing key " + file + " is not a usable RSA private key: " + e.getMessage(), e);
        }
        throw new IllegalStateException("the signing key " + file + " is neither a PEM nor a JWK");
    }

    private static RSAKey fromJwk(String json) throws ParseException, JOSEException {
        JWK jwk = JWK.parse(json);
        if (!(jwk instanceof RSAKey rsa) || !rsa.isPrivate()) {
            throw new IllegalArgumentException("the JWK is no RSA private key");
        }
        if (rsa.getKeyID() != null && !rsa.getKeyID().isBlank()) {
            return rsa;
        }
        return new RSAKey.Builder(rsa).keyIDFromThumbprint().build();
    }

    private static RSAKey fromPem(String pem) throws GeneralSecurityException, JOSEException {
        if (!pem.startsWith(PEM_BEGIN) || !pem.contains(PEM_END)) {
            throw new IllegalArgumentException("only a PKCS#8 PEM (BEGIN PRIVATE KEY) is supported");
        }
        String base64 = pem.substring(PEM_BEGIN.length(), pem.indexOf(PEM_END)).replaceAll("\\s", "");
        KeyFactory factory = KeyFactory.getInstance("RSA");
        if (!(factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64))) instanceof RSAPrivateCrtKey key)) {
            throw new IllegalArgumentException("the key has no public parts");
        }
        RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(new RSAPublicKeySpec(key.getModulus(), key.getPublicExponent()));
        return new RSAKey.Builder(publicKey).privateKey(key).keyIDFromThumbprint().build();
    }
}
