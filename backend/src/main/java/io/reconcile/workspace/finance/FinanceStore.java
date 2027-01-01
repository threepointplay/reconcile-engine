package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.finance.FinanceModels.*;
import io.reconcile.workspace.persistence.DatabaseJson;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class FinanceStore {
    static final String STATUS =
            """
            CASE WHEN remaining_minor = total_minor THEN CASE WHEN kind = 'invoice' THEN 'OUTSTANDING' ELSE 'UNAPPLIED' END
                 WHEN remaining_minor > 0 THEN 'PARTIAL'
                 WHEN kind = 'invoice' THEN 'SETTLED' ELSE 'ALLOCATED' END
            """;
    private static final String SETTLEMENT =
            """
            SELECT s.*, r.id AS reversed_by, COALESCE((
                SELECT jsonb_agg(jsonb_build_object('paymentId', a.payment_id, 'invoiceId', a.invoice_id,
                                      'amountMinor', a.amount_minor::text, 'currency', a.currency,
                                      'paymentSourceId', p.source_id, 'invoiceSourceId', i.source_id) ORDER BY a.payment_id, a.invoice_id)
                FROM workspace_allocation a
                JOIN workspace_record p ON p.workspace_id = a.workspace_id AND p.id = a.payment_id
                JOIN workspace_record i ON i.workspace_id = a.workspace_id AND i.id = a.invoice_id
                WHERE a.workspace_id = s.workspace_id AND a.settlement_id = COALESCE(s.reverses_id, s.id)
            ), '[]'::jsonb) AS lines
            FROM workspace_settlement s LEFT JOIN workspace_settlement r
            ON r.workspace_id = s.workspace_id AND r.reverses_id = s.id
            """;

    final JdbcTemplate jdbc;
    final DatabaseJson json;
    private final ObjectMapper mapper;

    FinanceStore(JdbcTemplate jdbc, DatabaseJson json, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.json = json;
        this.mapper = mapper;
    }

    Workspace workspace(UUID id, boolean lock) {
        return jdbc
                .query(
                        "SELECT * FROM reconciliation_workspace WHERE id = ? AND NOT archived"
                                + (lock ? " FOR UPDATE" : ""),
                        FinanceStore::workspace,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.missing("Workspace"));
    }

    static Workspace workspace(ResultSet row, int position) throws SQLException {
        return new Workspace(
                uuid(row, "id"),
                row.getString("name"),
                row.getLong("revision"),
                row.getTimestamp("created_at").toInstant());
    }

    void changed(UUID id) {
        jdbc.update("UPDATE reconciliation_workspace SET revision = revision + 1 WHERE id = ?", id);
    }

    List<Control> controls(UUID id) {
        return jdbc.query(
                "SELECT * FROM workspace_control WHERE workspace_id = ? ORDER BY currency",
                (row, position) ->
                        new Control(
                                row.getString("currency"),
                                row.getString("invoice_total"),
                                row.getString("outstanding"),
                                row.getString("payment_total"),
                                row.getString("unapplied"),
                                row.getString("allocated"),
                                row.getBoolean("valid")),
                id);
    }

    void assertControls(UUID id) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
                SELECT EXISTS(SELECT 1 FROM workspace_control WHERE workspace_id = ? AND NOT valid)
                """,
                        Boolean.class,
                        id))) {
            throw new IllegalStateException("Workspace financial control check failed");
        }
    }

    static Balance balance(ResultSet row, int position) throws SQLException {
        return new Balance(
                uuid(row, "id"),
                Kind.valueOf(row.getString("kind")),
                row.getString("source_namespace"),
                row.getString("source_id"),
                row.getString("customer_key"),
                row.getString("invoice_reference"),
                row.getObject("event_date", LocalDate.class),
                row.getString("currency"),
                row.getString("total_minor"),
                row.getString("remaining_minor"),
                row.getString("status"),
                uuid(row, "import_id"),
                row.getInt("source_record"));
    }

    List<Balance> balances(UUID workspace, UUID[] ids) {
        return jdbc.query(
                "SELECT *, "
                        + STATUS
                        + " AS status FROM workspace_balance WHERE workspace_id = ? AND id = ANY (?)",
                statement -> {
                    statement.setObject(1, workspace);
                    statement.setArray(2, statement.getConnection().createArrayOf("uuid", ids));
                },
                FinanceStore::balance);
    }

    PageResult<Balance> records(
            UUID id, Kind kind, String search, String state, int page, int size) {
        return records(id, kind, search, state, page, size, "");
    }

    PageResult<Balance> records(
            UUID id, Kind kind, String search, String state, int page, int size, String currency) {
        var filters = new java.util.ArrayList<Object>(List.of(id, kind.name(), search, search));
        String where =
                """
                WHERE workspace_id = ? AND kind = ? AND
                   (strpos(identifier, ?) > 0 OR strpos(COALESCE(customer_key, ''), ?) > 0)
                """
                        + switch (state) {
                            case "AVAILABLE" -> " AND remaining_minor > 0";
                            case "APPLIED" -> " AND remaining_minor < total_minor";
                            case "" -> "";
                            default -> {
                                filters.add(state);
                                yield " AND (" + STATUS + ") = ?";
                            }
                        };
        if (!currency.isEmpty()) {
            where += " AND currency = ?";
            filters.add(currency);
        }
        return page(
                "SELECT *, " + STATUS + " AS status FROM workspace_balance " + where,
                "SELECT count(*) FROM workspace_balance " + where,
                "source_id, id",
                page,
                size,
                FinanceStore::balance,
                filters.toArray());
    }

    ImportBatch importBatch(UUID id, UUID batch) {
        return jdbc
                .query(
                        "SELECT * FROM workspace_import WHERE workspace_id = ? AND id = ?",
                        this::importBatch,
                        id,
                        batch)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.missing("Import batch"));
    }

    ImportBatch importBatch(ResultSet row, int position) throws SQLException {
        return new ImportBatch(
                uuid(row, "id"),
                Kind.valueOf(row.getString("kind")),
                row.getString("source_namespace"),
                row.getString("filename"),
                row.getString("content_sha256"),
                row.getTimestamp("created_at").toInstant(),
                mapper.treeToValue(json.read(row.getString("result")), ImportPreview.class));
    }

    PageResult<ImportBatch> imports(UUID id, int page, int size) {
        String where = " FROM workspace_import WHERE workspace_id = ?";
        return page(
                "SELECT *" + where,
                "SELECT count(*)" + where,
                "created_at DESC, id",
                page,
                size,
                this::importBatch,
                id);
    }

    Settlement settlement(UUID id, UUID operation) {
        return jdbc
                .query(
                        SETTLEMENT + " WHERE s.workspace_id = ? AND s.id = ?",
                        this::settlement,
                        id,
                        operation)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.missing("Settlement"));
    }

    PageResult<Settlement> settlements(UUID id, UUID record, int page, int size) {
        String where = " WHERE s.workspace_id = ?";
        if (record != null) {
            where +=
                    """
                     AND EXISTS (SELECT 1 FROM workspace_allocation a WHERE a.workspace_id = s.workspace_id
                                  AND a.settlement_id = COALESCE(s.reverses_id, s.id)
                                  AND (a.invoice_id = ? OR a.payment_id = ?))
                    """;
        }
        return page(
                SETTLEMENT + where,
                "SELECT count(*) FROM workspace_settlement s" + where,
                "s.created_at DESC, s.id",
                page,
                size,
                this::settlement,
                record == null ? new Object[] {id} : new Object[] {id, record, record});
    }

    private Settlement settlement(ResultSet row, int position) throws SQLException {
        List<PostedLine> lines =
                mapper.readerForListOf(PostedLine.class).readValue(row.getString("lines"));
        return new Settlement(
                uuid(row, "id"),
                row.getString("type"),
                row.getString("actor"),
                row.getString("reason"),
                uuid(row, "reverses_id"),
                uuid(row, "reversed_by"),
                row.getTimestamp("created_at").toInstant(),
                lines,
                uuid(row, "source_exception_id"));
    }

    <T> PageResult<T> page(
            String select,
            String count,
            String order,
            int page,
            int size,
            org.springframework.jdbc.core.RowMapper<T> mapper,
            Object... filters) {
        Object[] parameters = java.util.Arrays.copyOf(filters, filters.length + 2);
        parameters[filters.length] = size;
        parameters[filters.length + 1] = (long) page * size;
        long total = jdbc.queryForObject(count, Long.class, filters);
        return new PageResult<>(
                jdbc.query(select + " ORDER BY " + order + " LIMIT ? OFFSET ?", mapper, parameters),
                page,
                size,
                total);
    }

    static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }
}
