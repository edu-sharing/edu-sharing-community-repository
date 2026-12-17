package org.edu_sharing.spring.security.server.oauth2.persistence;

import org.edu_sharing.alfresco.service.ConnectionDBAlfresco;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;

/**
 * An in-memory H2 database in PostgreSQL mode that stands in for the database of alfresco in the persistence tests of the oauth2 tables. The
 * tables are created by {@link OAuth2SchemaInitializer} itself, the way production creates them.
 */
public final class OAuth2PersistenceTestDatabase {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    public OAuth2PersistenceTestDatabase() {
        // a database of its own per test, kept alive after the last connection is closed
        String url = "jdbc:h2:mem:oauth2_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";
        this.dataSource = new DriverManagerDataSource(url, "sa", "");
        this.jdbcTemplate = new JdbcTemplate(dataSource);
        // the one thing of the initializer H2 does not know: PostgreSQL's short name of the type
        jdbcTemplate.execute("CREATE DOMAIN IF NOT EXISTS timestamptz AS TIMESTAMP WITH TIME ZONE");
    }

    public JdbcTemplate jdbcTemplate() {
        return jdbcTemplate;
    }

    /** Runs the initializer once against this database. */
    public void initializeSchema() {
        // the initializer executes its statements on the connection of alfresco (ConnectionDBAlfresco needs the alfresco application context),
        // which is the connection of this database here
        try (MockedConstruction<ConnectionDBAlfresco> ignored = Mockito.mockConstruction(ConnectionDBAlfresco.class, (mock, context) -> {
            Mockito.when(mock.getConnection()).thenAnswer(invocation -> dataSource.getConnection());
            Mockito.doAnswer(invocation -> {
                invocation.<Connection>getArgument(0).close();
                return null;
            }).when(mock).cleanUp(any(Connection.class));
        })) {
            new OAuth2SchemaInitializer(jdbcTemplate).init();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
