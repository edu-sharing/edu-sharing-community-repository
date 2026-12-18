package org.edu_sharing.spring.security.server.oauth2.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.typesafe.config.Config;
import com.typesafe.config.ConfigBeanFactory;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.repository.server.tools.security.Signing;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataConfig;
import org.springframework.stereotype.Component;

import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;

@Slf4j
@Component
public class OAuth2ConfigService {

    public static final String CONFIG_PATH = "security.authentication.oauth2";

    /** The removed key of F-008 AC-16, below {@link #CONFIG_PATH}. */
    static final String REMOVED_REFRESH_TOKEN_MAX_AGE_KEY = "clientIdMetadataDocuments.refreshTokenMaxAge";

    /**
     * F-008 AC-16: a configured {@code clientIdMetadataDocuments.refreshTokenMaxAge} is ignored; logs a warning that names its successor.
     *
     * @return the warnings that were logged
     */
    public List<String> warnAboutIgnoredKeys() {
        return warnAboutIgnoredKeys(LightbendConfigLoader.get().getConfig(CONFIG_PATH));
    }

    static List<String> warnAboutIgnoredKeys(Config oauth2) {
        List<String> warnings = new ArrayList<>();
        if (oauth2.hasPath(REMOVED_REFRESH_TOKEN_MAX_AGE_KEY)) {
            String warning = CONFIG_PATH + "." + REMOVED_REFRESH_TOKEN_MAX_AGE_KEY + " is ignored, use " + CONFIG_PATH
                    + ".publicClientRefreshTokenMaxAge (or refreshTokenMaxAge of a static client)";
            log.warn(warning);
            warnings.add(warning);
        }
        return warnings;
    }

    public OAuth2Config getDefaultConfig() {
        Config config = LightbendConfigLoader.get().getConfig(CONFIG_PATH);
        return ConfigBeanFactory.create(config, OAuth2Config.class);
    }

    /**
     * The allow-list of Client ID Metadata Documents (F-005), read from the current configuration.
     *
     * @param issuer       the issuer of the authorization server, which no entry may name; null if it is not known
     * @param restAudience the audience of the REST API, which no entry may list as resource; null if it is not known
     */
    public ClientIdMetadataConfig getClientIdMetadataConfig(String issuer, String restAudience) {
        OAuth2Config config = getDefaultConfig();
        Set<String> staticClientIds = new HashSet<>();
        if (config.getClients() != null) {
            config.getClients().forEach(client -> staticClientIds.add(client.getClientId()));
        }
        return ClientIdMetadataConfig.of(config.getClientIdMetadataDocuments().getEntries(), issuer, restAudience, staticClientIds);
    }


    /**
     * The signing key of the authorization server: the private key {@link ApplicationInfo#KEY_OAUTH2_PRIVATE_KEY} of the home
     * application. It lives in the properties shared by all nodes, so every node signs and verifies with the same key and the
     * DPoP nonce key derived from it is the same everywhere. It is created at startup by
     * {@link org.edu_sharing.repository.update.KeyGenerator}.
     */
    public JWKSource<SecurityContext> getJwkSource() throws Exception {
        ApplicationInfo homeRepo = ApplicationInfoList.getHomeRepository();
        log.info("loading the signing key of the authorization server");
        JWKSet jwkSet = new JWKSet(toRsaKey(homeRepo.getOauth2PrivateKey()));
        return (jwkSelector, securityContext) -> jwkSelector.select(jwkSet);
    }

    /**
     * @param b64PrivateKey base64 of the PKCS#8 encoded RSA private key, as stored by the KeyGenerator
     * @return the key pair as JWK, the key id is the RFC 7638 thumbprint of the public key
     */
    static RSAKey toRsaKey(String b64PrivateKey) throws GeneralSecurityException, JOSEException {
        if (StringUtils.isBlank(b64PrivateKey)) {
            throw new IllegalStateException("the home application has no " + ApplicationInfo.KEY_OAUTH2_PRIVATE_KEY
                    + " (it is created at startup by the KeyGenerator), the authorization server cannot sign");
        }
        PrivateKey privateKey = new Signing().getPemPrivateKey(b64PrivateKey.trim(), CCConstants.SECURITY_KEY_ALGORITHM);
        if (!(privateKey instanceof RSAPrivateCrtKey crtKey)) {
            throw new IllegalStateException(ApplicationInfo.KEY_OAUTH2_PRIVATE_KEY + " is not an RSA private key with public parts");
        }
        RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance(CCConstants.SECURITY_KEY_ALGORITHM)
                .generatePublic(new RSAPublicKeySpec(crtKey.getModulus(), crtKey.getPublicExponent()));
        return new RSAKey.Builder(publicKey).privateKey(crtKey).keyIDFromThumbprint().build();
    }

}
