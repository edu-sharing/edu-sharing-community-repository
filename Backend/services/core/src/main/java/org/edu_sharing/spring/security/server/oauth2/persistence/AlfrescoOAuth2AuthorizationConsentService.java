package org.edu_sharing.spring.security.server.oauth2.persistence;

import lombok.extern.slf4j.Slf4j;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsentService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.function.Supplier;

/**
 * Stores the consent of a user to a client. A consent that cannot be read, stored or removed is a storage failure (F-008 AC-20): it is logged once
 * with its cause and raised as {@link OAuth2StorageException}, never swallowed, so that no authorization is granted on the strength of a consent
 * that was not stored. Reading is not retried; storing and removing run in the transaction helper handed in, see
 * {@link AlfrescoOAuth2AuthorizationService#storageTransactionHelper}.
 */
@Slf4j
public class AlfrescoOAuth2AuthorizationConsentService implements OAuth2AuthorizationConsentService {

    private final JdbcOAuth2AuthorizationConsentService delegate;
    private final RetryingTransactionHelper transactionHelper;

    public AlfrescoOAuth2AuthorizationConsentService(JdbcOperations jdbcOperations,
                                                     RegisteredClientRepository registeredClientRepository,
                                                     RetryingTransactionHelper transactionHelper){
        this.delegate = new JdbcOAuth2AuthorizationConsentService(jdbcOperations, registeredClientRepository);
        this.transactionHelper = transactionHelper;
    }

    @Override
    public void save(OAuth2AuthorizationConsent authorizationConsent) {
        guarded("store an authorization consent", () -> transactionHelper.doInTransaction(() -> {
            this.delegate.save(authorizationConsent);
            return null;
        }));
    }

    @Override
    public void remove(OAuth2AuthorizationConsent authorizationConsent) {
        guarded("remove an authorization consent", () -> transactionHelper.doInTransaction(() -> {
            this.delegate.remove(authorizationConsent);
            return null;
        }));
    }

    @Override
    public OAuth2AuthorizationConsent findById(String registeredClientId, String principalName) {
        return guarded("read an authorization consent", () -> this.delegate.findById(registeredClientId, principalName));
    }

    private <T> T guarded(String what, Supplier<T> action) {
        try {
            return action.get();
        } catch (RuntimeException e) {
            Throwable failure = AlfrescoOAuth2AuthorizationService.causeOf(e, OAuth2StorageException.class);
            OAuth2StorageException exception = failure != null ? (OAuth2StorageException) failure
                    : new OAuth2StorageException("could not " + what, e);
            log.error("could not {}", what, exception.getCause() != null ? exception.getCause() : exception);
            throw exception;
        }
    }
}
