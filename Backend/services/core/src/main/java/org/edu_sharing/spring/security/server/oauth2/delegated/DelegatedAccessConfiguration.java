package org.edu_sharing.spring.security.server.oauth2.delegated;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyType;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.repository.server.tools.security.HomeRepositorySigner;
import org.edu_sharing.spring.conditions.ConditionalOnProperty;
import org.edu_sharing.spring.security.server.oauth2.OAuth2TokenService;
import org.edu_sharing.spring.security.server.oauth2.ResourceAudienceTokenCustomizer;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

/**
 * The beans of the delegated, key-bound access of connectors (EDUC-5). Only with the authorization server enabled.
 */
@Configuration
@ConditionalOnProperty(name = OAuth2ConfigService.CONFIG_PATH + ".enabled", havingValue = "true")
public class DelegatedAccessConfiguration {

    /**
     * Chosen by {@code security.authentication.oauth2.replayStore} (F-008 AC-27 to AC-32): Redis when the deployment configures it for the
     * sessions ({@code conf/redisson.yaml}), otherwise memory (single node, refused in a cluster).
     */
    @Bean
    public ReplayStore replayStore(OAuth2ConfigService configService, CacheManager cacheManager) {
        // the cluster plugin makes its Hazelcast cache manager the primary one; without it the primary one is the local map of the core
        boolean cluster = !(cacheManager instanceof ConcurrentMapCacheManager);
        return ReplayStoreFactory.create(ReplayStoreFactory.defaultRedissonConfig(), configService.getDefaultConfig().getReplayStore(), cluster);
    }

    /** The nonce key is derived from the signing key of the authorization server, which is the same on all nodes ({@code oauth2_private_key} of the home application, shared by the cluster). */
    @Bean
    public DPoPNonceService dPoPNonceService(JWKSource<SecurityContext> jwkSource) throws JOSEException {
        JWKSelector selector = new JWKSelector(new JWKMatcher.Builder().keyType(KeyType.RSA).privateOnly(true).build());
        JWK key = jwkSource.get(selector, null).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("the authorization server has no RSA signing key"));
        return new DPoPNonceService(DPoPNonceService.deriveKey(key.toRSAKey().toRSAPrivateKey()));
    }

    @Bean
    public DPoPProofValidator dPoPProofValidator(ReplayStore replayStore, DPoPNonceService nonceService) {
        return new DPoPProofValidator(replayStore, ApplicationInfoList::getHomeRepository, nonceService);
    }

    @Bean
    public LaunchTokenVerifier launchTokenVerifier(HomeRepositorySigner signer, ReplayStore replayStore) {
        return new LaunchTokenVerifier(signer, replayStore);
    }

    /**
     * The one customizer of the access token claims (Spring takes a single bean and chains it after its own customizer): the claims of a delegated
     * access and the audience of a granted resource.
     */
    @Bean
    public OAuth2TokenCustomizer<JwtEncodingContext> resourceAudienceTokenCustomizer() {
        return new ResourceAudienceTokenCustomizer();
    }

    @Bean
    public DelegatedAccessAuthenticator delegatedAccessAuthenticator(OAuth2TokenService tokenService, DPoPProofValidator proofValidator) {
        return new DelegatedAccessAuthenticator(tokenService, proofValidator, ApplicationInfoList::getHomeRepository,
                AuthenticationToolAPI::getInstance);
    }
}
