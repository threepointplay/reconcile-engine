package io.reconcile.workspace.processing;

import io.reconcile.workspace.persistence.AuditLog;
import io.reconcile.workspace.processing.ProcessingContract.Failure;
import io.reconcile.workspace.processing.ProcessingContract.Input;
import io.reconcile.workspace.processing.ProcessingContract.Request;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** PostgreSQL queue with finite retries and a lease token that fences every terminal write. */
@Service
public class JobQueue {

    private final JdbcClient jdbc;
    private final AuditLog audit;

    public JobQueue(JdbcClient jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record Claim(UUID jobId, UUID runId, UUID token, int attempt) {}

    private record Expired(UUID jobId, UUID runId, int attempt, boolean failed) {}

    /**
     * Claims one eligible job without waiting for competing workers. PostgreSQL time determines
     * lease expiry independently of worker clocks.
     */
    @Transactional
    public Optional<Claim> claim() {
        UUID token = UUID.randomUUID();
        Optional<Claim> claim =
                jdbc.sql(
                                """
                WITH next_job AS (
                    SELECT id FROM processing_job
                    WHERE status = 'QUEUED' AND available_at <= clock_timestamp()
                    ORDER BY available_at, id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE processing_job j
                SET status = 'RUNNING', attempt = j.attempt + 1, lease_token = :token,
                    lease_until = clock_timestamp() + interval '180 seconds'
                FROM next_job
                WHERE j.id = next_job.id
                RETURNING j.id, j.run_id, j.lease_token, j.attempt
                """)
                        .param("token", token)
                        .query(CLAIM_MAPPER)
                        .optional();

        claim.ifPresent(
                job ->
                        audit.append(
                                job.runId(),
                                null,
                                null,
                                "worker",
                                "JOB_STARTED",
                                Map.of("jobId", job.jobId(), "attempt", job.attempt())));
        return claim;
    }

    public Request request(Claim job) {
        return jdbc.sql(
                        """
                SELECT r.review_window_days, r.ai_enabled, i.sha256, i.content, p.sha256, p.content
                FROM reconciliation_run r
                JOIN run_input i ON i.run_id = r.id AND i.kind = 'invoice'
                JOIN run_input p ON p.run_id = r.id AND p.kind = 'payment'
                WHERE r.id = :id
                """)
                .param("id", job.runId())
                .query(
                        (row, index) ->
                                new Request(
                                        ProcessingContract.VERSION,
                                        job.runId(),
                                        job.jobId(),
                                        row.getInt(1),
                                        row.getBoolean(2),
                                        new Input(row.getString(3), row.getBytes(4)),
                                        new Input(row.getString(5), row.getBytes(6))))
                .single();
    }

    /**
     * Returns expired jobs to the queue or records a visible terminal failure at the retry limit.
     */
    @Transactional
    public void recoverExpired() {
        List<Expired> expired =
                jdbc.sql(
                                """
                WITH abandoned AS (
                    SELECT id FROM processing_job
                    WHERE status = 'RUNNING' AND lease_until <= clock_timestamp()
                    ORDER BY lease_until
                    LIMIT 100 FOR UPDATE SKIP LOCKED
                )
                UPDATE processing_job j
                SET status = CASE WHEN attempt = 3 THEN 'FAILED' ELSE 'QUEUED' END,
                    finished_at = CASE WHEN attempt = 3 THEN clock_timestamp() END,
                    error_code = CASE WHEN attempt = 3 THEN 'LEASE_EXPIRED' END,
                    error_message = CASE WHEN attempt = 3 THEN 'The worker did not finish before its lease expired.' END,
                    lease_token = NULL, lease_until = NULL, available_at = clock_timestamp()
                FROM abandoned
                WHERE j.id = abandoned.id
                RETURNING j.id, j.run_id, j.attempt, j.status
                """)
                        .query(
                                (row, index) ->
                                        new Expired(
                                                row.getObject(1, UUID.class),
                                                row.getObject(2, UUID.class),
                                                row.getInt(3),
                                                row.getString(4).equals("FAILED")))
                        .list();
        for (Expired job : expired) {
            audit.append(
                    job.runId(),
                    null,
                    null,
                    "worker",
                    job.failed() ? "JOB_FAILED" : "JOB_REQUEUED",
                    Map.of(
                            "jobId",
                            job.jobId(),
                            "attempt",
                            job.attempt(),
                            "code",
                            "LEASE_EXPIRED"));
        }
    }

    /** Applies failure only while the worker still owns the live lease. */
    @Transactional
    public void fail(Claim job, Failure failure) {
        boolean retry = failure.retryable() && job.attempt() < 3;
        int changed =
                jdbc.sql(
                                """
                UPDATE processing_job
                SET status = :status, lease_token = NULL, lease_until = NULL,
                    finished_at = CASE WHEN :retry THEN NULL ELSE clock_timestamp() END,
                    available_at = clock_timestamp() + (attempt * interval '3 seconds'),
                    error_code = :code, error_message = :message
                WHERE id = :id AND status = 'RUNNING' AND lease_token = :token
                  AND lease_until > clock_timestamp()
                """)
                        .param("status", retry ? "QUEUED" : "FAILED")
                        .param("retry", retry)
                        .param("code", retry ? null : failure.code())
                        .param("message", retry ? null : failure.message())
                        .param("id", job.jobId())
                        .param("token", job.token())
                        .update();
        if (changed > 0) {
            audit.append(
                    job.runId(),
                    null,
                    null,
                    "worker",
                    retry ? "JOB_REQUEUED" : "JOB_FAILED",
                    Map.of("jobId", job.jobId(), "attempt", job.attempt(), "code", failure.code()));
        }
    }

    private static final RowMapper<Claim> CLAIM_MAPPER =
            (row, index) ->
                    new Claim(
                            row.getObject(1, UUID.class),
                            row.getObject(2, UUID.class),
                            row.getObject(3, UUID.class),
                            row.getInt(4));
}
