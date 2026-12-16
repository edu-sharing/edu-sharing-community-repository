package org.edu_sharing.spring.security.server.oauth2.persistence;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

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

    private static int count(JdbcTemplate jdbc, String sql) {
        Integer count = jdbc.queryForObject(sql, Integer.class);
        return count == null ? 0 : count;
    }
}
