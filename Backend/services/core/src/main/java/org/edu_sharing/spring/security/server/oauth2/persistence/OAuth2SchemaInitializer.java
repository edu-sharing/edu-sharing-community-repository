package org.edu_sharing.spring.security.server.oauth2.persistence;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.edu_sharing.alfresco.service.ConnectionDBAlfresco;
import org.edu_sharing.spring.conditions.ConditionalOnProperty;
import org.edu_sharing.spring.security.server.oauth2.cimd.ClientIdMetadataDocumentStore;
import org.edu_sharing.spring.security.server.oauth2.config.OAuth2ConfigService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

@Slf4j
@Component("oAuth2SchemaInitializer")
@ConditionalOnProperty(name = OAuth2ConfigService.CONFIG_PATH + ".enabled", havingValue = "true")
public class OAuth2SchemaInitializer {

    private final JdbcTemplate jdbcTemplate;

    public OAuth2SchemaInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void init() throws Exception {
        log.info("Initializing OAuth2 schema...");

        if (!tableExists("oauth2_authorization")) {
            executeSqlFromClasspath(
                    "org/springframework/security/oauth2/server/authorization/oauth2-authorization-schema.sql");
        }

        if (!tableExists("oauth2_authorization_consent")) {
            executeSqlFromClasspath(
                    "org/springframework/security/oauth2/server/authorization/oauth2-authorization-consent-schema.sql");
        }

        // not part of the spring schema: an authorization that waits for the consent of the user carries no
        // token yet and therefore no expires_at, this is the only way OAuth2AuthorizationCleanupJob can tell
        // its age. spring names its columns explicitly on insert and update, so the extra column stays
        // untouched by it. rows that exist before the column is added get the time of the migration.
        executeSql("ALTER TABLE oauth2_authorization ADD COLUMN IF NOT EXISTS created_at timestamptz DEFAULT CURRENT_TIMESTAMP");

        // not part of the spring schema either: the id of the authorization an exchanged authorization (F-002) was made from, so that the
        // exchanged tokens end with it. additive and idempotent, rows that exist stay valid (no value)
        executeSql("ALTER TABLE oauth2_authorization ADD COLUMN IF NOT EXISTS parent_id varchar(100)");
        executeSql("CREATE INDEX IF NOT EXISTS idx_oauth2_authorization_parent_id ON oauth2_authorization (parent_id)");

        // the column of the earlier design of the reuse detection (F-005 AC-51): the hash of the refresh token rotated last. it is no longer read
        // or written (F-008 AC-14), but stays so that a rollback of the application finds it. additive and idempotent, rows that exist stay valid
        executeSql("ALTER TABLE oauth2_authorization ADD COLUMN IF NOT EXISTS rotated_refresh_token_hash varchar(100)");
        executeSql("CREATE INDEX IF NOT EXISTS idx_oauth2_authorization_rotated_refresh_token_hash ON oauth2_authorization (rotated_refresh_token_hash)");

        // the sha-256 hash of every refresh token rotated out of an authorization of a public client (F-008 AC-12), to recognise the reuse of
        // any of them. the hash is the primary key, so that of two concurrent refreshes with the same token only one insert succeeds. the rows
        // go with their authorization
        executeSql("CREATE TABLE IF NOT EXISTS oauth2_rotated_refresh_token ("
                + "hash varchar(100) NOT NULL PRIMARY KEY, "
                + "authorization_id varchar(100) NOT NULL REFERENCES oauth2_authorization (id) ON DELETE CASCADE)");
        executeSql("CREATE INDEX IF NOT EXISTS idx_oauth2_rotated_refresh_token_authorization_id ON oauth2_rotated_refresh_token (authorization_id)");
        copyRotatedHashes();

        // the last good client metadata document of an allowed client (F-005 AC-38): id is the base64url sha-256 of the client id, 43
        // characters, the same on every node. nothing of the tables above is touched
        executeSql("CREATE TABLE IF NOT EXISTS " + ClientIdMetadataDocumentStore.TABLE + " ("
                + "id varchar(100) NOT NULL PRIMARY KEY, "
                + "client_id text NOT NULL, "
                + "document text NOT NULL, "
                + "fetched_at timestamptz NOT NULL, "
                + "expires_at timestamptz NOT NULL)");
    }

    /**
     * F-008 AC-14: a hash of the old column that is not in the table yet is copied. Idempotent, also when several nodes start at once: a node
     * whose statement meets the rows of another one (unique violation) runs it again, which then copies what is still missing. Plain SQL
     * without {@code ON CONFLICT}, so that it runs on the PostgreSQL of the deployment and on the H2 of the tests alike.
     */
    private void copyRotatedHashes() throws Exception {
        String sql = "INSERT INTO oauth2_rotated_refresh_token (hash, authorization_id) "
                + "SELECT a.rotated_refresh_token_hash, a.id FROM oauth2_authorization a WHERE a.rotated_refresh_token_hash IS NOT NULL "
                + "AND NOT EXISTS (SELECT 1 FROM oauth2_rotated_refresh_token r WHERE r.hash = a.rotated_refresh_token_hash)";
        for (int attempt = 1; ; attempt++) {
            try {
                executeSql(sql);
                return;
            } catch (SQLException e) {
                if (attempt >= 3 || !isUniqueViolation(e)) {
                    throw e;
                }
                log.info("the rotated refresh token hashes are copied by another node as well, running the copy again");
            }
        }
    }

    private static boolean isUniqueViolation(SQLException e) {
        for (SQLException current = e; current != null; current = current.getNextException()) {
            if ("23505".equals(current.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private boolean tableExists(String tableName) {
        Integer count = jdbcTemplate.query(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_name = ?",
                ps -> ps.setString(1, tableName.toLowerCase()),
                rs -> rs.next() ? rs.getInt(1) : 0
        );
        return count != null && count > 0;
    }

    private void executeSqlFromClasspath(String path) throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Schema file not found: " + path);
            }
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);

            sql = sql.replace("attributes blob","attributes text");
            sql = sql.replace("_metadata blob","_metadata varchar(2000)");

            sql = sql.replace("blob", "text");

            executeSql(sql);
        }
    }

    private void executeSql(String sql) throws Exception {
        ConnectionDBAlfresco dbAlf = new ConnectionDBAlfresco();
        Connection con = dbAlf.getConnection();
        try {
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) {
                    try (PreparedStatement ps = con.prepareStatement(statement)) {
                        ps.executeUpdate();
                    }
                }
            }
            con.commit();
        } catch (Exception e) {
            con.rollback();
            throw e;
        } finally {
            dbAlf.cleanUp(con);
        }
    }
}
