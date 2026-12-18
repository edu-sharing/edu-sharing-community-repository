package org.edu_sharing.spring.security.server.oauth2.persistence;

import lombok.extern.slf4j.Slf4j;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.service.transaction.TransactionService;
import org.edu_sharing.spring.conditions.ConditionalOnProperty;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import javax.sql.DataSource;

@Slf4j
@Configuration
@ConditionalOnProperty(name = OAuth2ConfigService.CONFIG_PATH + ".enabled", havingValue = "true")
public class OAuth2SchemaConfiguration {

    @Bean
    public JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    /**
     * The helper the storage services store and remove with (F-008 AC-20), an instance of its own: a bean of type {@link RetryingTransactionHelper}
     * would be a second candidate for every injection of the shared helper of Alfresco, which stays as it is.
     */
    private static RetryingTransactionHelper storageHelper(TransactionService transactionService) {
        return AlfrescoOAuth2AuthorizationService.storageTransactionHelper(transactionService);
    }

    @DependsOn("oAuth2SchemaInitializer")
    @Bean
    public OAuth2AuthorizationService authorizationService(
            JdbcTemplate jdbcTemplate,
            RegisteredClientRepository registeredClientRepository,
            TransactionService transactionService) {

        log.info("Initializing OAuth2AuthorizationService");
        return new AlfrescoOAuth2AuthorizationService(jdbcTemplate, registeredClientRepository, storageHelper(transactionService));
    }

    @DependsOn("oAuth2SchemaInitializer")
    @Bean
    public OAuth2AuthorizationConsentService auth2AuthorizationConsentService(JdbcOperations jdbcOperations, RegisteredClientRepository registeredClientRepository, TransactionService transactionService) {
        return new AlfrescoOAuth2AuthorizationConsentService(jdbcOperations, registeredClientRepository, storageHelper(transactionService));
    }
}
