package com.sprint;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * High-concurrency PostgreSQL Job Queue backed by plain JDBC.
 *
 * Uses `SELECT ... FOR UPDATE SKIP LOCKED` inside an atomic CTE (`WITH ... UPDATE ... RETURNING`)
 * so 20+ concurrent workers can pull jobs simultaneously with:
 *   - ZERO duplicate claims
 *   - ZERO lock-wait blocking between workers
 *   - ZERO database deadlocks
 */
public class JobQueueRepository {

    public record Job(long id, String status, String payload, int attempts) {}

    private final DataSource dataSource;

    public JobQueueRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Initializes the `jobs` schema (used during integration verification).
     */
    public void createSchema() throws SQLException {
        String ddl = """
            CREATE TABLE IF NOT EXISTS jobs (
                id       BIGSERIAL PRIMARY KEY,
                status   VARCHAR(20) NOT NULL,
                payload  TEXT NOT NULL,
                attempts INT NOT NULL DEFAULT 0
            );
            CREATE INDEX IF NOT EXISTS idx_jobs_pending ON jobs (id) WHERE status = 'PENDING';
            """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(ddl)) {
            stmt.execute();
        }
    }

    /**
     * Enqueues a new job in PENDING state.
     */
    public void enqueue(String payload) throws SQLException {
        String sql = "INSERT INTO jobs (status, payload, attempts) VALUES ('PENDING', ?, 0)";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, payload);
            stmt.executeUpdate();
        }
    }

    /**
     * Atomically claims the next available PENDING job without blocking sibling workers.
     *
     * WHY `FOR UPDATE SKIP LOCKED` IS THE INDUSTRY STANDARD FOR DB QUEUES:
     *   - Plain `SELECT ... FOR UPDATE`: Worker 2 blocks waiting for Worker 1's transaction
     *     to commit, serializing all 20 workers into a single-file bottleneck.
     *   - `SELECT ... FOR UPDATE SKIP LOCKED`: If Worker 1 currently holds a row lock on
     *     Job #1, PostgreSQL immediately skips Job #1 and hands Job #2 to Worker 2!
     *   - Wrapping inside a single `WITH next_job AS (...) UPDATE ... RETURNING *` statement
     *     guarantees atomicity in ONE database round-trip with zero deadlock risk.
     */
    public Optional<Job> claimNextPendingJob() {
        String claimSql = """
            WITH next_job AS (
                SELECT id
                FROM jobs
                WHERE status = 'PENDING'
                ORDER BY id ASC
                LIMIT 1
                FOR UPDATE SKIP LOCKED
            )
            UPDATE jobs
            SET status = 'PROCESSING',
                attempts = attempts + 1
            FROM next_job
            WHERE jobs.id = next_job.id
            RETURNING jobs.id, jobs.status, jobs.payload, jobs.attempts
            """;

        try (Connection conn = dataSource.getConnection()) {
            // Explicit transaction boundary for deterministic commit/rollback control
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(claimSql);
                 ResultSet rs = stmt.executeQuery()) {

                Optional<Job> claimed = Optional.empty();
                if (rs.next()) {
                    claimed = Optional.of(new Job(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getString("payload"),
                        rs.getInt("attempts")
                    ));
                }
                conn.commit();
                return claimed;

            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to claim next pending job", e);
        }
    }
}
