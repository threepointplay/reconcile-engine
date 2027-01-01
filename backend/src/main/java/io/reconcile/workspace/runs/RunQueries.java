package io.reconcile.workspace.runs;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.Artifact;
import io.reconcile.workspace.api.ApiModels.AuditEvent;
import io.reconcile.workspace.api.ApiModels.Control;
import io.reconcile.workspace.api.ApiModels.Dataset;
import io.reconcile.workspace.api.ApiModels.JobStatus;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.api.ApiModels.RecordKind;
import io.reconcile.workspace.api.ApiModels.Run;
import io.reconcile.workspace.api.ApiModels.RunDetail;
import io.reconcile.workspace.api.ApiModels.Summary;
import io.reconcile.workspace.persistence.DatabaseJson;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** Read models for run history, control totals, provenance, and downloadable artifacts. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class RunQueries {

    private static final RowMapper<Run> OVERVIEW =
            (row, index) -> {
                var finished = row.getTimestamp("finished_at");
                return new Run(
                        row.getObject("id", UUID.class),
                        row.getObject("job_id", UUID.class),
                        JobStatus.valueOf(row.getString("status")),
                        row.getInt("attempt"),
                        row.getTimestamp("created_at").toInstant(),
                        finished == null ? null : finished.toInstant(),
                        row.getInt("review_window_days"),
                        row.getBoolean("ai_enabled"),
                        row.getString("error_code"),
                        row.getString("error_message"));
            };
    private final JdbcClient jdbc;
    private final DatabaseJson json;

    public RunQueries(JdbcClient jdbc, DatabaseJson json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public PageResult<Run> list(JobStatus status, int page, int size) {
        String filter = " FROM run_overview WHERE status = coalesce(cast(:status as text), status)";
        String value = status == null ? null : status.name();
        var rows =
                jdbc.sql(
                                "SELECT *"
                                        + filter
                                        + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
                        .param("status", value)
                        .param("limit", size)
                        .param("offset", (long) page * size)
                        .query(OVERVIEW)
                        .list();
        long count =
                jdbc.sql("SELECT count(*)" + filter)
                        .param("status", value)
                        .query(Long.class)
                        .single();
        return new PageResult<>(rows, page, size, count);
    }

    public Run required(UUID runId) {
        return jdbc.sql("SELECT * FROM run_overview WHERE id = :id")
                .param("id", runId)
                .query(OVERVIEW)
                .optional()
                .orElseThrow(() -> ApiException.missing("Run"));
    }

    public Run job(UUID jobId) {
        return jdbc.sql("SELECT * FROM run_overview WHERE job_id = :id")
                .param("id", jobId)
                .query(OVERVIEW)
                .optional()
                .orElseThrow(() -> ApiException.missing("Job"));
    }

    public RunDetail detail(UUID runId) {
        Run run = required(runId);
        List<Dataset> inputs =
                jdbc.sql(
                                """
                SELECT kind, filename, sha256, octet_length(content) AS bytes
                FROM run_input WHERE run_id = :run ORDER BY kind
                """)
                        .param("run", runId)
                        .query(
                                (row, index) ->
                                        new Dataset(
                                                RecordKind.valueOf(row.getString(1)),
                                                row.getString(2),
                                                row.getString(3),
                                                row.getInt(4)))
                        .list();
        List<Artifact> artifacts =
                jdbc.sql(
                                """
                SELECT filename, sha256, octet_length(content)
                FROM run_artifact WHERE run_id = :run ORDER BY filename
                """)
                        .param("run", runId)
                        .query(
                                (row, index) ->
                                        new Artifact(
                                                row.getString(1), row.getString(2), row.getInt(3)))
                        .list();
        long count =
                jdbc.sql("SELECT count(*) FROM exception_record WHERE run_id = :run")
                        .param("run", runId)
                        .query(Long.class)
                        .single();
        var snapshot =
                jdbc.sql("SELECT version, sha256 FROM result_snapshot WHERE run_id = :run")
                        .param("run", runId)
                        .query((row, index) -> new Snapshot(row.getInt(1), row.getString(2)))
                        .optional();
        return new RunDetail(
                run,
                inputs,
                artifacts,
                count,
                snapshot.map(Snapshot::version).orElse(null),
                snapshot.map(Snapshot::sha256).orElse(null));
    }

    public Summary summary(UUID runId) {
        Run run = required(runId);
        if (run.status() != JobStatus.COMPLETED) {
            throw ApiException.conflict("RESULT_PENDING", "This run has no completed result.");
        }

        var snapshot =
                jdbc.sql("SELECT summary, controls FROM result_snapshot WHERE run_id = :run")
                        .param("run", runId)
                        .query(
                                (row, index) ->
                                        new SummaryRows(
                                                json.read(row.getString(1)),
                                                json.read(row.getString(2))))
                        .single();
        Map<String, Long> metrics = new LinkedHashMap<>();
        snapshot.metrics()
                .properties()
                .forEach(field -> metrics.put(field.getKey(), field.getValue().longValue()));

        List<ResolutionTotals> resolutions =
                jdbc.sql(
                                """
                SELECT currency, sum(amount_minor), count(*)
                FROM financial_resolution WHERE run_id = :run GROUP BY currency
                """)
                        .param("run", runId)
                        .query(
                                (row, index) ->
                                        new ResolutionTotals(
                                                row.getString(1),
                                                row.getBigDecimal(2).toBigIntegerExact(),
                                                row.getLong(3)))
                        .list();

        Map<String, BigInteger> deltas = new LinkedHashMap<>();
        long allocations = 0;
        for (ResolutionTotals resolution : resolutions) {
            deltas.put(resolution.currency(), resolution.minor());
            allocations += resolution.count();
        }
        List<Control> controls = new ArrayList<>();
        for (JsonNode row : snapshot.controls()) {
            RecordKind kind = RecordKind.valueOf(row.path("record_kind").textValue());
            String currency = row.path("currency").textValue();
            String originalConfirmed = row.path("confirmed_minor").textValue();
            String originalUnresolved = row.path("unresolved_minor").textValue();
            BigInteger delta =
                    kind == RecordKind.payment
                            ? deltas.getOrDefault(currency, BigInteger.ZERO)
                            : null;
            String confirmed =
                    originalConfirmed == null
                            ? null
                            : new BigInteger(originalConfirmed).add(delta).toString();
            String unresolved =
                    originalUnresolved == null
                            ? null
                            : new BigInteger(originalUnresolved).subtract(delta).toString();
            controls.add(
                    new Control(
                            kind,
                            currency,
                            row.path("raw_minor").textValue(),
                            row.path("accepted_minor").textValue(),
                            row.path("invalid_minor").textValue(),
                            row.path("duplicate_minor").textValue(),
                            originalConfirmed,
                            originalUnresolved,
                            delta == null ? null : delta.toString(),
                            confirmed,
                            unresolved,
                            row.path("raw_records").longValue(),
                            row.path("raw_unquantified_records").longValue(),
                            row.path("accepted_records").longValue(),
                            row.path("invalid_records").longValue(),
                            row.path("duplicate_records").longValue()));
        }

        Map<String, Long> categories = new LinkedHashMap<>();
        jdbc.sql(
                        """
                SELECT category, count(*) FROM exception_record
                WHERE run_id = :run GROUP BY category ORDER BY count(*) DESC, category
                """)
                .param("run", runId)
                .query((row, index) -> Map.entry(row.getString(1), row.getLong(2)))
                .list()
                .forEach(entry -> categories.put(entry.getKey(), entry.getValue()));
        return new Summary(metrics, controls, categories, allocations);
    }

    public Export export(UUID runId, String filename) {
        return jdbc.sql(
                        "SELECT sha256, content FROM run_artifact WHERE run_id = :run AND filename = :filename")
                .param("run", runId)
                .param("filename", filename)
                .query((row, index) -> new Export(filename, row.getString(1), row.getBytes(2)))
                .optional()
                .orElseThrow(() -> ApiException.missing("Artifact"));
    }

    public Download input(UUID runId, RecordKind kind) {
        return jdbc.sql(
                        "SELECT filename, sha256, content FROM run_input WHERE run_id = :run AND kind = :kind")
                .param("run", runId)
                .param("kind", kind.name())
                .query(
                        (row, index) ->
                                new Download(row.getString(1), row.getString(2), row.getBytes(3)))
                .optional()
                .orElseThrow(() -> ApiException.missing("Dataset"));
    }

    public PageResult<AuditEvent> audit(UUID runId, int page, int size) {
        required(runId);
        long total =
                jdbc.sql("SELECT count(*) FROM audit_event WHERE run_id = :run")
                        .param("run", runId)
                        .query(Long.class)
                        .single();
        List<AuditEvent> events =
                jdbc.sql(
                                """
                SELECT id, exception_id, resolution_id, occurred_at, actor, event_type, details
                FROM audit_event WHERE run_id = :run
                ORDER BY occurred_at DESC, id DESC
                LIMIT :size OFFSET :offset
                """)
                        .param("run", runId)
                        .param("size", size)
                        .param("offset", (long) page * size)
                        .query(
                                (row, index) ->
                                        new AuditEvent(
                                                row.getLong(1),
                                                row.getObject(2, UUID.class),
                                                row.getObject(3, UUID.class),
                                                row.getTimestamp(4).toInstant(),
                                                row.getString(5),
                                                row.getString(6),
                                                json.read(row.getString(7))))
                        .list();
        return new PageResult<>(events, page, size, total);
    }

    public record Export(String filename, String sha256, byte[] content) {}

    public record Download(String filename, String sha256, byte[] content) {}

    private record Snapshot(int version, String sha256) {}

    private record SummaryRows(JsonNode metrics, JsonNode controls) {}

    private record ResolutionTotals(String currency, BigInteger minor, long count) {}
}
