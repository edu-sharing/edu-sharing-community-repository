package org.edu_sharing.spring.security.server.oauth2.cimd;

import org.edu_sharing.spring.conditions.ConditionalOnProperty;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;

/**
 * The parts of the Client ID Metadata Documents (F-005) that live as long as the application: the fetcher with its backoff and the store with
 * its cache, which is the shared cache {@value ClientIdMetadataDocumentStore#CACHE} of the primary {@link CacheManager} (the clustered one with the
 * cluster plugin, else the local one). They are beans of their own, outside the refresh scope of the client repository, so that a refresh of the configuration
 * (which rebuilds the repository with the new allow-list, AC-42) keeps cache and backoff. {@code staleMaxAge} is read at startup.
 */
@Configuration
@ConditionalOnProperty(name = OAuth2ConfigService.CONFIG_PATH + ".enabled", havingValue = "true")
public class ClientIdMetadataConfiguration {

    @Bean
    public SafeDocumentFetcher clientIdMetadataDocumentFetcher() {
        return new SafeDocumentFetcher();
    }

    @Bean
    public ClientIdMetadataDocumentStore clientIdMetadataDocumentStore(SafeDocumentFetcher clientIdMetadataDocumentFetcher,
                                                                       JdbcTemplate jdbcTemplate, OAuth2ConfigService configService,
                                                                       CacheManager cacheManager) {
        Clock clock = Clock.systemUTC();
        return new ClientIdMetadataDocumentStore(clientIdMetadataDocumentFetcher, new ClientIdMetadataDocumentValidator(clock), jdbcTemplate,
                clock, configService.getDefaultConfig().getClientIdMetadataDocuments().getStaleMaxAge(), cacheManager);
    }
}
