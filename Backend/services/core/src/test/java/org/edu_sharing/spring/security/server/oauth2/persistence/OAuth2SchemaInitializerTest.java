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

    @Test
    @DisplayName("F-008 AC-12 creates the table of the rotated refresh tokens with the hash as primary key and the hashes of an authorization go with it")
    void createsTheTableOfTheRotatedRefreshTokens() {
        // Arrange
        OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
        JdbcTemplate jdbc = database.jdbcTemplate();
        database.initializeSchema();
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type) VALUES (?, ?, ?, ?)",
                "auth-1", "client", "alice", "authorization_code");
        jdbc.update("INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) VALUES ('h1', 'auth-1')");

        // Act
        database.initializeSchema();
        boolean duplicate;
        try {
            jdbc.update("INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) VALUES ('h1', 'auth-1')");
            duplicate = false;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            duplicate = true;
        }
        boolean orphan;
        try {
            jdbc.update("INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) VALUES ('h2', 'missing')");
            orphan = false;
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            orphan = true;
        }
        jdbc.update("DELETE FROM oauth2_authorization WHERE id = 'auth-1'");

        // Assert
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = 'oauth2_rotated_refresh_token'"));
        assertEquals(true, duplicate, "the hash is the primary key");
        assertEquals(true, orphan, "the authorization is referenced");
        assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM oauth2_rotated_refresh_token"), "ON DELETE CASCADE");
    }

    @Test
    @DisplayName("F-008 AC-14 copies a hash of the old column into the table at startup, idempotently")
    void copiesAHashOfTheOldColumnIntoTheTableAtStartupIdempotently() {
        // Arrange
        OAuth2PersistenceTestDatabase database = new OAuth2PersistenceTestDatabase();
        JdbcTemplate jdbc = database.jdbcTemplate();
        database.initializeSchema();
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type, rotated_refresh_token_hash) "
                + "VALUES ('with-hash', 'client', 'alice', 'authorization_code', 'old-hash')");
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type, rotated_refresh_token_hash) "
                + "VALUES ('already-copied', 'client', 'alice', 'authorization_code', 'copied-hash')");
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name, authorization_grant_type) "
                + "VALUES ('without-hash', 'client', 'alice', 'authorization_code')");
        jdbc.update("INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) VALUES ('copied-hash', 'already-copied')");

        // Act
        database.initializeSchema();
        database.initializeSchema();

        // Assert
        assertEquals(List.of("copied-hash", "old-hash"), jdbc.queryForList("SELECT hash FROM oauth2_rotated_refresh_token ORDER BY hash", String.class));
        assertEquals("with-hash", jdbc.queryForObject("SELECT authorization_id FROM oauth2_rotated_refresh_token WHERE hash = 'old-hash'", String.class));
        assertEquals("old-hash", jdbc.queryForObject("SELECT rotated_refresh_token_hash FROM oauth2_authorization WHERE id = 'with-hash'", String.class),
                "the old column is left as it is");
    }

    private static int count(JdbcTemplate jdbc, String sql) {
        Integer count = jdbc.queryForObject(sql, Integer.class);
        return count == null ? 0 : count;
    }
}
