package com.sprint;

import com.sprint.JobQueueRepository.Job;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RL-Grade Database Integration Verifier using Testcontainers + real PostgreSQL.
 *
 * Proves that under maximum concurrent contention (20 simultaneous workers competing
 * for 100 jobs), `FOR UPDATE SKIP LOCKED` achieves:
 *   1. Exactly 100 unique jobs claimed (no lost jobs)
 *   2. Zero duplicate claims (no double processing)
 *   3. Zero PostgreSQL deadlocks or serialization exceptions
 */
@Testcontainers
class JobQueueVerifierTest {

    // Spins up a real, disposable PostgreSQL 17 instance inside Docker for this test suite
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
        .withDatabaseName("job_queue_test")
        .withUsername("test")
        .withPassword("test");

    private PGSimpleDataSource dataSource;
    private JobQueueRepository repository;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());

        repository = new JobQueueRepository(dataSource);
        repository.createSchema();

        // Clean slate before each test run
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("TRUNCATE TABLE jobs RESTART IDENTITY")) {
            stmt.execute();
        }
    }

    @Test
    @DisplayName("20 concurrent workers claim 100 jobs via SKIP LOCKED with 0 duplicates and 0 deadlocks")
    void twentyConcurrentWorkersClaimHundredUniqueJobsWithoutDuplicatesOrDeadlocks() throws Exception {
        int totalJobs = 100;
        int workerThreads = 20;

        // 1. Seed exactly 100 PENDING jobs into PostgreSQL
        for (int i = 1; i <= totalJobs; i++) {
            repository.enqueue("payload-" + i);
        }

        // 2. Starting-Gun latches to force all 20 workers to hit PostgreSQL simultaneously
        CountDownLatch workersReady = new CountDownLatch(workerThreads);
        CountDownLatch startGun = new CountDownLatch(1);

        // Thread-safe list (NOT a Set!) so if a duplicate claim ever happened, it WOULD be recorded
        List<Job> allClaimedJobs = new CopyOnWriteArrayList<>();
        List<Throwable> databaseErrors = new CopyOnWriteArrayList<>();

        try (ExecutorService workerPool = Executors.newFixedThreadPool(workerThreads)) {
            List<Future<?>> futures = new ArrayList<>();

            for (int w = 0; w < workerThreads; w++) {
                futures.add(workerPool.submit(() -> {
                    try {
                        workersReady.countDown();
                        startGun.await(); // Park until all 20 threads are ready

                        // Each worker loops continuously until the queue is completely drained
                        while (true) {
                            Optional<Job> job = repository.claimNextPendingJob();
                            if (job.isEmpty()) {
                                break; // Queue empty -> worker exits cleanly
                            }
                            allClaimedJobs.add(job.get());
                        }
                    } catch (Throwable t) {
                        // Capture any PostgreSQL deadlock (SQLState 40P01) or connection error
                        databaseErrors.add(t);
                    }
                }));
            }

            // Wait for all 20 workers to line up at the barrier, then fire!
            assertThat(workersReady.await(10, TimeUnit.SECONDS)).isTrue();
            startGun.countDown();

            // Wait for all 20 workers to finish draining the queue
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        }

        // =====================================================================
        // DETERMINISTIC VERIFICATION INVARIANTS
        // =====================================================================

        // Invariant 1: ZERO deadlocks or SQL exceptions thrown by PostgreSQL
        assertThat(databaseErrors)
            .as("Expected 0 deadlocks or SQL errors under 20-thread contention")
            .isEmpty();

        // Invariant 2: Total claims across all 20 workers == 100 (no lost jobs)
        assertThat(allClaimedJobs)
            .as("Expected all 100 jobs to be claimed")
            .hasSize(totalJobs);

        // Invariant 3: All 100 claimed Job IDs are strictly unique (0 duplicate claims!)
        Set<Long> uniqueJobIds = ConcurrentHashMap.newKeySet();
        allClaimedJobs.forEach(job -> uniqueJobIds.add(job.id()));
        assertThat(uniqueJobIds)
            .as("Expected 100 distinct job IDs (0 duplicate claims)")
            .hasSize(totalJobs);

        // Invariant 4: Every claimed job transitioned to PROCESSING with attempts == 1
        assertThat(allClaimedJobs)
            .allSatisfy(job -> {
                assertThat(job.status()).isEqualTo("PROCESSING");
                assertThat(job.attempts()).isEqualTo(1);
            });

        // Invariant 5: Database state confirms 0 PENDING jobs remain
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT COUNT(*) FROM jobs WHERE status = 'PENDING'");
             ResultSet rs = stmt.executeQuery()) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getInt(1)).isZero();
        }
    }
}
