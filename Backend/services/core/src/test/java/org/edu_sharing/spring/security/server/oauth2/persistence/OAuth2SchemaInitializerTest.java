package org.edu_sharing.spring.security.server.oauth2.persistence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class OAuth2SchemaInitializerTest {

    @Test
    @DisplayName("F-002 AC-42 adds the column parent_id idempotently")
    void addsTheColumnParentIdIdempotently() {
        // Arrange
        OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
        JdbcTemplate jdbc = database.jdbcTemplate();
        database.initializeSchema();
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type) VALUES (?, ?, ?, ?)",
                "existing", "client", "alice", "authorization_code");

        // Act
        database.initializeSchema();

        // Assert
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'oauth2_authorization' AND column_name = 'parent_id'"));
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM information_schema.indexes WHERE table_name = 'oauth2_authorization' AND index_name = 'idx_oauth2_authorization_parent_id'"));
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM oauth2_authorization WHERE id = 'existing'"));
        assertNull(jdbc.queryForObject("SELECT parent_id FROM oauth2_authorization WHERE id = 'existing'", String.class));
    }

    @Test
    @DisplayName("F-005 AC-38 creates the client document table idempotently")
    void createsTheClientDocumentTableIdempotently() {
        // Arrange
        OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
        JdbcTemplate jdbc = database.jdbcTemplate();
        database.initializeSchema();
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type) VALUES (?, ?, ?, ?)",
                "existing", "client", "alice", "authorization_code");
        jdbc.update("INSERT INTO oauth2_client_id_metadata_document (id, client_id, document, fetched_at, expires_at) "
                        + "VALUES (?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "hash", "https://client.example.org/client.json", "{}");

        // Act
        database.initializeSchema();

        // Assert
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'oauth2_client_id_metadata_document'"));
        for (String column : List.of("id", "client_id", "document", "fetched_at", "expires_at")) {
            assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'oauth2_client_id_metadata_document' AND column_name = '" + column + "'"), column);
        }
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM oauth2_client_id_metadata_document WHERE id = 'hash'"), "a row stays");
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM oauth2_authorization WHERE id = 'existing'"), "the existing tables and rows stay untouched");
        // the column of the reuse detection of refresh tokens (AC-51), used in a later step
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM information_schema.columns WHERE table_name = 'oauth2_authorization' AND column_name = 'rotated_refresh_token_hash'"));
        assertNull(jdbc.queryForObject("SELECT rotated_refresh_token_hash FROM oauth2_authorization WHERE id = 'existing'", String.class));
    }

    private static int count(JdbcTemplate jdbc, String sql) {
        Integer count = jdbc.queryForObject(sql, Integer.class);
        return count == null ? 0 : count;
    }
}
