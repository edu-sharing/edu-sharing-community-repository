package org.edu_sharing.service.nodeservice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IfMatchTest {

    @Test
    void absentHeader_isUnconditional() {
        // Arrange
        String header = null;

        // Act
        IfMatch ifMatch = IfMatch.parse(header);

        // Assert
        assertFalse(ifMatch.isConditional());
        assertTrue(ifMatch.matches("123"));
    }

    @Test
    void blankHeader_isUnconditional() {
        // Arrange
        String header = "   ";

        // Act
        IfMatch ifMatch = IfMatch.parse(header);

        // Assert
        assertFalse(ifMatch.isConditional());
    }

    @Test
    void wildcard_isUnconditional() {
        // Arrange
        String header = " * ";

        // Act
        IfMatch ifMatch = IfMatch.parse(header);

        // Assert
        assertFalse(ifMatch.isConditional());
        assertTrue(ifMatch.matches(null));
    }

    @Test
    void quotedTag_matchesCurrentHash() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"123\"");

        // Act
        boolean matches = ifMatch.matches("123");

        // Assert
        assertTrue(ifMatch.isConditional());
        assertTrue(matches);
    }

    @Test
    void unquotedTag_matchesCurrentHash() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse(" 123 ");

        // Act
        boolean matches = ifMatch.matches("123");

        // Assert
        assertTrue(matches);
    }

    @Test
    void list_matchesWhenSecondTagMatches() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"1\", \"2\" ,\"3\"");

        // Act
        boolean matches = ifMatch.matches("2");

        // Assert
        assertTrue(matches);
    }

    @Test
    void weakTag_neverMatches() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("W/\"123\"");

        // Act
        boolean matches = ifMatch.matches("123");

        // Assert
        assertTrue(ifMatch.isConditional());
        assertFalse(matches);
    }

    @Test
    void listOfOnlyWeakTags_neverMatches() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("W/\"1\", W/\"2\"");

        // Act
        boolean matchesFirst = ifMatch.matches("1");
        boolean matchesSecond = ifMatch.matches("2");

        // Assert
        assertTrue(ifMatch.isConditional());
        assertFalse(matchesFirst);
        assertFalse(matchesSecond);
    }

    @Test
    void weakAndStrongTags_strongOneMatches() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("W/\"1\", \"2\"");

        // Act / Assert
        assertTrue(ifMatch.matches("2"));
        assertFalse(ifMatch.matches("1"));
    }

    @Test
    void negativeHash_quotedAndUnquotedMatch() {
        // Arrange
        IfMatch quoted = IfMatch.parse("\"-123\"");
        IfMatch unquoted = IfMatch.parse("-123");

        // Act
        boolean quotedMatches = quoted.matches("-123");
        boolean unquotedMatches = unquoted.matches("-123");

        // Assert
        assertTrue(quotedMatches);
        assertTrue(unquotedMatches);
    }

    @Test
    void mismatch_doesNotMatch() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"123\"");

        // Act
        boolean matches = ifMatch.matches("124");

        // Assert
        assertFalse(matches);
    }

    @Test
    void conditionalWithoutCurrentHash_doesNotMatch() {
        // Arrange
        IfMatch ifMatch = IfMatch.parse("\"123\"");

        // Act
        boolean matches = ifMatch.matches(null);

        // Assert
        assertFalse(matches);
    }

    @Test
    void toETag_quotesHash() {
        // Arrange / Act / Assert
        assertEquals("\"-5\"", IfMatch.toETag("-5"));
        assertNull(IfMatch.toETag(null));
    }
}
