package io.reconcile.workspace.review;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.Advisory;
import io.reconcile.workspace.api.ApiModels.Candidate;
import io.reconcile.workspace.api.ApiModels.Decision;
import io.reconcile.workspace.api.ApiModels.ExceptionDetail;
import io.reconcile.workspace.api.ApiModels.ExceptionItem;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.api.ApiModels.RecordKind;
import io.reconcile.workspace.api.ApiModels.Resolution;
import io.reconcile.workspace.api.ApiModels.ReviewAction;
import io.reconcile.workspace.api.ApiModels.ReviewState;
import io.reconcile.workspace.persistence.DatabaseJson;
import io.reconcile.workspace.runs.RunQueries;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Run-scoped investigation reads over the immutable evidence and current review state. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ExceptionQueries {

    private static final String EXCEPTIONS_WITH_ALLOCATION =
            """
            FROM exception_record e
            LEFT JOIN financial_resolution f ON f.run_id = e.run_id
                AND ((e.kind = 'payment' AND f.exception_id = e.id)
                     OR (e.kind = 'invoice' AND f.invoice_source_row = e.source_row))
            """;
    private static final String QUEUE_FILTER =
            """
            WHERE e.run_id = :run
              AND (CAST(:category AS text) IS NULL OR e.category = :category)
              AND (CAST(:state AS text) IS NULL OR e.review_state = :state)
              AND (CAST(:kind AS text) IS NULL OR e.kind = :kind)
              AND (CAST(:allocated AS boolean) IS NULL OR (f.id IS NOT NULL) = :allocated)
              AND (strpos(lower(coalesce(e.record_id, '')), lower(:search)) > 0
                   OR strpos(lower(coalesce(e.payload ->> 'invoice_reference', '')), lower(:search)) > 0)
            """;
    private static final String ITEM_COLUMNS = "e.*, f.id IS NOT NULL AS allocated ";
    private static final String DECISIONS =
            """
            SELECT d.*, f.id AS resolution_id
            FROM review_decision d
            LEFT JOIN financial_resolution f ON f.run_id = d.run_id AND f.decision_id = d.id
            WHERE d.run_id = :run AND d.exception_id = :id
            """;

    private final JdbcClient jdbc;
    private final DatabaseJson json;
    private final RunQueries runs;

    public ExceptionQueries(JdbcClient jdbc, DatabaseJson json, RunQueries runs) {
        this.jdbc = jdbc;
        this.json = json;
        this.runs = runs;
    }

    public PageResult<ExceptionItem> list(
            UUID runId,
            String search,
            String category,
            ReviewState state,
            RecordKind kind,
            Boolean allocated,
            int page,
            int size) {
        runs.required(runId);
        long total =
                filters(
                                "SELECT count(*) " + EXCEPTIONS_WITH_ALLOCATION + QUEUE_FILTER,
                                runId,
                                search,
                                category,
                                state,
                                kind,
                                allocated)
                        .query(Long.class)
                        .single();
        List<ExceptionItem> items =
                filters(
                                "SELECT "
                                        + ITEM_COLUMNS
                                        + EXCEPTIONS_WITH_ALLOCATION
                                        + QUEUE_FILTER
                                        + """
                ORDER BY CASE WHEN e.kind = 'payment' THEN 0 ELSE 1 END, e.source_row
                LIMIT :size OFFSET :offset
                """,
                                runId,
                                search,
                                category,
                                state,
                                kind,
                                allocated)
                        .param("size", size)
                        .param("offset", (long) page * size)
                        .query((row, index) -> item(row, json.read(row.getString("payload"))))
                        .list();
        return new PageResult<>(items, page, size, total);
    }

    private JdbcClient.StatementSpec filters(
            String sql,
            UUID runId,
            String search,
            String category,
            ReviewState state,
            RecordKind kind,
            Boolean allocated) {
        return jdbc.sql(sql)
                .param("run", runId)
                .param("category", category)
                .param("state", state == null ? null : state.name())
                .param("kind", kind == null ? null : kind.name())
                .param("allocated", allocated)
                .param("search", search.strip());
    }

    public ExceptionDetail detail(UUID runId, UUID id) {
        Record record = required(runId, id);
        ExceptionItem item = record.item();
        ObjectNode original = (ObjectNode) record.payload();
        original.set("raw_record", json.read(original.path("raw_record").textValue()));

        List<Candidate> candidates =
                jdbc.sql(
                                """
                SELECT e.invoice_source_row, e.currency, e.amount_minor, e.payload,
                       NOT EXISTS (SELECT 1 FROM financial_resolution f
                                   WHERE f.run_id = e.run_id AND f.invoice_source_row = e.invoice_source_row) AS available
                FROM candidate_evidence e
                WHERE e.run_id = :run AND e.exception_id = :id ORDER BY e.invoice_source_row
                """)
                        .param("run", runId)
                        .param("id", id)
                        .query(
                                (row, index) -> {
                                    JsonNode payload = json.read(row.getString("payload"));
                                    JsonNode evidence = payload.path("evidence");
                                    return new Candidate(
                                            row.getLong(1),
                                            evidence.path("invoice_id").textValue(),
                                            row.getString(2),
                                            row.getString(3),
                                            evidence.path("date_distance_days").intValue(),
                                            evidence.path("candidate_count").longValue(),
                                            row.getBoolean("available") && !item.allocated(),
                                            payload.path("invoice"));
                                })
                        .list();

        List<Advisory> advisory =
                jdbc.sql(
                                """
                SELECT rank, invoice_source_row, payload
                FROM ai_advisory WHERE run_id = :run AND exception_id = :id ORDER BY rank
                """)
                        .param("run", runId)
                        .param("id", id)
                        .query(
                                (row, index) -> {
                                    JsonNode payload = json.read(row.getString("payload"));
                                    String evidence = payload.path("evidence").textValue();
                                    int rank = row.getInt(1);
                                    return new Advisory(
                                            payload.path("status").textValue(),
                                            payload.path("explanation").textValue(),
                                            rank == 0 ? null : rank,
                                            row.getObject(2, Long.class),
                                            evidence == null ? null : json.read(evidence),
                                            payload.path("discrepancies").textValue(),
                                            payload.path("requested_model").textValue(),
                                            payload.path("prompt_version").textValue());
                                })
                        .list();

        Resolution resolution =
                jdbc.sql(
                                """
                SELECT id, decision_id, invoice_source_row, currency, amount_minor
                FROM financial_resolution
                WHERE run_id = :run AND (exception_id = :id OR (:invoice AND invoice_source_row = :line))
                """)
                        .param("run", runId)
                        .param("id", id)
                        .param("invoice", item.kind() == RecordKind.invoice)
                        .param("line", item.sourceRow())
                        .query(
                                (row, index) ->
                                        new Resolution(
                                                row.getObject(1, UUID.class),
                                                row.getObject(2, UUID.class),
                                                row.getLong(3),
                                                row.getString(4),
                                                row.getString(5)))
                        .optional()
                        .orElse(null);
        return new ExceptionDetail(item, original, candidates, advisory, resolution);
    }

    public PageResult<Decision> decisions(UUID runId, UUID id, int page, int size) {
        required(runId, id);
        long total =
                jdbc.sql(
                                "SELECT count(*) FROM review_decision WHERE run_id = :run AND exception_id = :id")
                        .param("run", runId)
                        .param("id", id)
                        .query(Long.class)
                        .single();
        List<Decision> history =
                jdbc.sql(
                                DECISIONS
                                        + " ORDER BY d.resulting_version DESC LIMIT :size OFFSET :offset")
                        .param("run", runId)
                        .param("id", id)
                        .param("size", size)
                        .param("offset", (long) page * size)
                        .query(ExceptionQueries::decision)
                        .list();
        return new PageResult<>(history, page, size, total);
    }

    private Record required(UUID runId, UUID id) {
        return jdbc.sql(
                        "SELECT "
                                + ITEM_COLUMNS
                                + EXCEPTIONS_WITH_ALLOCATION
                                + "WHERE e.run_id = :run AND e.id = :id")
                .param("run", runId)
                .param("id", id)
                .query(
                        (row, index) -> {
                            JsonNode payload = json.read(row.getString("payload"));
                            return new Record(item(row, payload), payload);
                        })
                .optional()
                .orElseThrow(() -> ApiException.missing("Exception"));
    }

    private static ExceptionItem item(ResultSet row, JsonNode payload) throws SQLException {
        return new ExceptionItem(
                row.getObject("id", UUID.class),
                RecordKind.valueOf(row.getString("kind")),
                row.getLong("source_row"),
                row.getString("record_id"),
                row.getString("category"),
                payload.path("explanation").textValue(),
                payload.path("currency").asText(payload.path("raw_currency").textValue()),
                payload.path("amount_minor").textValue(),
                ReviewState.valueOf(row.getString("review_state")),
                row.getInt("version"),
                row.getBoolean("allocated"));
    }

    static Decision decision(ResultSet row, int index) throws SQLException {
        return new Decision(
                row.getObject("id", UUID.class),
                row.getObject("exception_id", UUID.class),
                row.getString("actor"),
                row.getTimestamp("occurred_at").toInstant(),
                ReviewAction.valueOf(row.getString("action")),
                row.getString("reason"),
                row.getObject("invoice_source_row", Long.class),
                ReviewState.valueOf(row.getString("previous_state")),
                ReviewState.valueOf(row.getString("resulting_state")),
                row.getInt("resulting_version"),
                row.getObject("resolution_id", UUID.class));
    }

    private record Record(ExceptionItem item, JsonNode payload) {}
}
