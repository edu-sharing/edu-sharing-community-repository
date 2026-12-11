package org.edu_sharing.repository.server;

import org.alfresco.service.cmr.repository.ContentData;
import org.edu_sharing.service.nodeservice.ContentHashMismatchException;
import org.edu_sharing.service.nodeservice.IfMatch;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MCAlfrescoAPIClientIfMatchTest {

    private static final ContentData CURRENT = new ContentData("contentUrl://store/a.bin", "text/plain", 5L, "UTF-8");

    @Test
    void noCondition_passesWithoutReadingContent() {
        // Arrange
        IfMatch ifMatch = null;

        // Act / Assert
        assertDoesNotThrow(() -> MCAlfrescoAPIClient.checkIfMatch(ifMatch, CURRENT));
        assertDoesNotThrow(() -> MCAlfrescoAPIClient.checkIfMatch(IfMatch.parse("*"), null));
    }

    @Test
    void matchingHash_passes() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"" + CURRENT.hashCode() + "\"");

        // Act / Assert
        assertDoesNotThrow(() -> MCAlfrescoAPIClient.checkIfMatch(ifMatch, CURRENT));
    }

    @Test
    void mismatch_throwsWithCurrentHash() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"1\"");

        // Act
        ContentHashMismatchException e = assertThrows(ContentHashMismatchException.class,
                () -> MCAlfrescoAPIClient.checkIfMatch(ifMatch, CURRENT));

        // Assert
        assertEquals("" + CURRENT.hashCode(), e.getCurrentHash());
    }

    @Test
    void nodeWithoutContent_mismatchWithNullHash() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"1\"");

        // Act
        ContentHashMismatchException e = assertThrows(ContentHashMismatchException.class,
                () -> MCAlfrescoAPIClient.checkIfMatch(ifMatch, null));

        // Assert
        assertEquals(null, e.getCurrentHash());
    }
}
