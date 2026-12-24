package com.oliveresm.youtubeclone.video;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Holds the locks of a statement until it is closed. Its connection is not one of the pool. */
class Blocker implements AutoCloseable {

    private final Connection connection;
    private final Statement statement;

    Blocker(PostgreSQLContainer postgres, String sql) throws SQLException {
        connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        connection.setAutoCommit(false);
        statement = connection.createStatement();
        statement.execute(sql);
    }

    void waitForBlocked(int count) throws Exception {
        Instant limit = Instant.now().plus(Duration.ofSeconds(20));
        while (blocked() < count) {
            assertThat(Instant.now()).as("%s threads should be waiting", count).isBefore(limit);
            Thread.sleep(20);
        }
    }

    /** Keeps the changes of the statement and releases its locks. */
    void commit() throws SQLException {
        connection.commit();
    }

    private int blocked() throws SQLException {
        // The statistics are frozen inside a transaction
        statement.execute("SELECT pg_stat_clear_snapshot()");
        try (ResultSet result = statement.executeQuery("""
                SELECT count(*) FROM pg_stat_activity
                 WHERE datname = current_database() AND wait_event_type = 'Lock'
                """)) {
            result.next();
            return result.getInt(1);
        }
    }

    @Override
    public void close() throws SQLException {
        connection.rollback();
        connection.close();
    }
}
