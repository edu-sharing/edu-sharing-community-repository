package org.edu_sharing.spring.security.server.oauth2.persistence;

import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.repo.transaction.RetryingTransactionHelper.RetryingTransactionCallback;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationConsent;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AlfrescoOAuth2AuthorizationConsentServiceTest {

    @Test
    @DisplayName("F-008 AC-20 a consent that cannot be read, stored or removed is a storage failure and is no longer swallowed")
    void aConsentThatCannotBeReadStoredOrRemovedIsAStorageFailure() {
        // Arrange
        JdbcOperations failing = Mockito.mock(JdbcOperations.class, invocation -> {
            throw new DataAccessResourceFailureException("the database is down");
        });
        RetryingTransactionHelper helper = Mockito.mock(RetryingTransactionHelper.class);
        Mockito.when(helper.doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any()))
                .thenAnswer(invocation -> invocation.<RetryingTransactionCallback<Object>>getArgument(0).execute());
        AlfrescoOAuth2AuthorizationConsentService underTest = new AlfrescoOAuth2AuthorizationConsentService(failing,
                Mockito.mock(RegisteredClientRepository.class), helper);
        OAuth2AuthorizationConsent consent = OAuth2AuthorizationConsent.withId("client", "alice").authority(new SimpleGrantedAuthority("SCOPE_read")).build();

        // Act
        OAuth2StorageException store = assertThrows(OAuth2StorageException.class, () -> underTest.save(consent));
        OAuth2StorageException remove = assertThrows(OAuth2StorageException.class, () -> underTest.remove(consent));
        OAuth2StorageException read = assertThrows(OAuth2StorageException.class, () -> underTest.findById("client", "alice"));

        // Assert
        for (OAuth2StorageException exception : java.util.List.of(store, remove, read)) {
            assertFalse(org.springframework.security.core.AuthenticationException.class.isInstance(exception));
            assertTrue(exception.getCause() instanceof DataAccessResourceFailureException);
        }
        Mockito.verify(helper, Mockito.times(2)).doInTransaction(Mockito.<RetryingTransactionCallback<Object>>any());
    }
}
