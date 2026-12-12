package io.reconcile.workspace.processing;

import io.reconcile.workspace.persistence.AuditLog;
import io.reconcile.workspace.persistence.DatabaseJson;
import io.reconcile.workspace.processing.JobQueue.Claim;
import io.reconcile.workspace.processing.ResultValidator.Validated;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** Publishes an accepted processor response as a single, immutable application snapshot. */
@Service
public class ResultPublisher {

    private static final int BATCH_SIZE = 500;

    private final JdbcClient jdbc;
    private final JdbcTemplate batches;
    private final DatabaseJson json;
    private final AuditLog audit;

    public ResultPublisher(
            JdbcClient jdbc, JdbcTemplate batches, DatabaseJson json, AuditLog audit) {
        this.jdbc = jdbc;
        this.batches = batches;
        this.json = json;
        this.audit = audit;
    }

    /**
     * Takes the live lease before writing any result rows. The update holds the job lock until
     * commit. If any insert fails, the status and all evidence roll back together.
     *
     * @return whether this attempt won publication
     */
    @Transactional
    public boolean publish(Claim job, Validated validated) {
        int owned =
                jdbc.sql(
                                """
                UPDATE processing_job
                SET status = 'COMPLETED', finished_at = clock_timestamp(), lease_token = NULL, lease_until = NULL
                WHERE id = :id AND run_id = :run AND lease_token = :token
                  AND status = 'RUNNING' AND lease_until > clock_timestamp()
                """)
                        .param("id", job.jobId())
                        .param("run", job.runId())
                        .param("token", job.token())
                        .update();
        if (owned == 0) {
            return false;
        }

        UUID runId = job.runId();
        var response = validated.received();
        var result = response.result();
        jdbc.sql(
                        """
                INSERT INTO result_snapshot (run_id, version, sha256, summary, controls, matches, invoices)
                VALUES (:run, :version, :hash, CAST(:summary AS jsonb), CAST(:controls AS jsonb),
                        CAST(:matches AS jsonb), CAST(:invoices AS jsonb))
                """)
                .param("run", runId)
                .param("version", result.version())
                .param("hash", response.sha256())
                .param("summary", json.write(validated.summary()))
                .param("controls", json.write(result.controlTotals()))
                .param("matches", json.write(result.matches()))
                .param("invoices", json.write(result.invoiceStatus()))
                .update();

        Map<Long, UUID> paymentExceptions = new HashMap<>();
        batches.batchUpdate(
                """
                INSERT INTO exception_record (id, run_id, kind, source_row, record_id, category, payload)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """,
                result.exceptions(),
                BATCH_SIZE,
                (statement, row) -> {
                    UUID exceptionId = UUID.randomUUID();
                    String kind = row.get("record_kind").textValue();
                    long line = row.get("source_row").longValue();
                    if (kind.equals("payment")) {
                        paymentExceptions.put(line, exceptionId);
                    }

                    statement.setObject(1, exceptionId);
                    statement.setObject(2, runId);
                    statement.setString(3, kind);
                    statement.setLong(4, line);
                    statement.setString(5, row.get("record_id").textValue());
                    statement.setString(6, row.get("category").textValue());
                    statement.setString(7, json.write(row));
                });

        Map<Long, JsonNode> invoices = new HashMap<>();
        for (JsonNode invoice : result.invoiceStatus()) {
            invoices.put(invoice.get("source_row").longValue(), invoice);
        }
        batches.batchUpdate(
                """
                INSERT INTO candidate_evidence
                    (run_id, exception_id, invoice_source_row, currency, amount_minor, payload)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
                """,
                validated.candidates(),
                BATCH_SIZE,
                (statement, row) -> {
                    long line = row.invoiceRow();
                    statement.setObject(1, runId);
                    statement.setObject(2, paymentExceptions.get(row.paymentRow()));
                    statement.setLong(3, line);
                    statement.setString(4, row.currency());
                    statement.setLong(5, row.amountMinor());
                    statement.setString(
                            6,
                            json.write(
                                    Map.of(
                                            "evidence",
                                            row.payload(),
                                            "invoice",
                                            invoices.get(line))));
                });

        batches.batchUpdate(
                """
                INSERT INTO ai_advisory (run_id, exception_id, rank, invoice_source_row, payload)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                """,
                result.advisory(),
                BATCH_SIZE,
                (statement, row) -> {
                    statement.setObject(1, runId);
                    statement.setObject(
                            2, paymentExceptions.get(row.get("payment_source_row").longValue()));
                    statement.setInt(3, row.get("rank").asInt(0));
                    JsonNode invoiceLine = row.get("invoice_source_row");
                    statement.setObject(4, invoiceLine.isNull() ? null : invoiceLine.longValue());
                    statement.setString(5, json.write(row));
                });

        for (var artifact : result.artifacts()) {
            jdbc.sql(
                            """
                    INSERT INTO run_artifact (run_id, filename, sha256, content)
                    VALUES (:run, :name, :hash, :content)
                    """)
                    .param("run", runId)
                    .param("name", artifact.name())
                    .param("hash", artifact.sha256())
                    .param("content", artifact.content())
                    .update();
        }
        audit.append(
                runId,
                null,
                null,
                "worker",
                "JOB_COMPLETED",
                Map.of(
                        "jobId",
                        job.jobId(),
                        "attempt",
                        job.attempt(),
                        "resultSha256",
                        response.sha256(),
                        "exceptions",
                        result.exceptions().size()));
        return true;
    }
}
