package org.edu_sharing.restservices;

import com.typesafe.config.ConfigFactory;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import org.alfresco.error.AlfrescoRuntimeException;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.restservices.shared.ErrorResponse;
import org.edu_sharing.service.authority.AuthorityServiceHelper;
import org.edu_sharing.service.nodeservice.ContentHashMismatchException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class DAOPreconditionFailedExceptionTest {

    @Test
    void mapping_wrappedMismatch_becomesPreconditionFailed() {
        // Arrange
        Throwable wrapped = new RuntimeException(new AlfrescoRuntimeException("Failed", new ContentHashMismatchException("-7")));

        // Act
        DAOException mapped = DAOException.mapping(wrapped);

        // Assert
        DAOPreconditionFailedException e = assertInstanceOf(DAOPreconditionFailedException.class, mapped);
        assertEquals("-7", e.getCurrentHash());
    }

    @Test
    void createResponse_is412WithHashDetailAndETag() {
        // Arrange
        DAOException e = DAOException.mapping(new ContentHashMismatchException("-7"));

        // Act
        Response response;
        try (MockedStatic<LightbendConfigLoader> config = Mockito.mockStatic(LightbendConfigLoader.class);
             MockedStatic<AuthorityServiceHelper> authority = Mockito.mockStatic(AuthorityServiceHelper.class)) {
            config.when(LightbendConfigLoader::get).thenReturn(ConfigFactory.parseString(
                    "security.logging.displayLevel.default=minimal\nsecurity.logging.displayLevel.admin=minimal"));
            authority.when(AuthorityServiceHelper::isAdmin).thenReturn(false);
            response = ErrorResponse.createResponse(e);
        }

        // Assert
        assertEquals(412, response.getStatus());
        assertEquals("\"-7\"", response.getHeaderString(HttpHeaders.ETAG));
        assertEquals("-7", ((ErrorResponse) response.getEntity()).getDetails().get("hash"));
    }

    @Test
    void createResponse_withoutCurrentHash_hasNoETag() {
        // Arrange
        DAOException e = DAOException.mapping(new ContentHashMismatchException(null));

        // Act
        Response response;
        try (MockedStatic<LightbendConfigLoader> config = Mockito.mockStatic(LightbendConfigLoader.class);
             MockedStatic<AuthorityServiceHelper> authority = Mockito.mockStatic(AuthorityServiceHelper.class)) {
            config.when(LightbendConfigLoader::get).thenReturn(ConfigFactory.parseString(
                    "security.logging.displayLevel.default=minimal\nsecurity.logging.displayLevel.admin=minimal"));
            authority.when(AuthorityServiceHelper::isAdmin).thenReturn(false);
            response = ErrorResponse.createResponse(e);
        }

        // Assert
        assertEquals(412, response.getStatus());
        assertFalse(response.getHeaders().containsKey(HttpHeaders.ETAG));
    }
}
