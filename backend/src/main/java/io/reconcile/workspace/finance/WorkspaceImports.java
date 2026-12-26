package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.finance.FinanceModels.*;
import io.reconcile.workspace.finance.SourceCsv.Facts;
import io.reconcile.workspace.finance.SourceCsv.Row;
import io.reconcile.workspace.persistence.Fingerprints;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class WorkspaceImports {
    private final FinanceStore store;

    WorkspaceImports(FinanceStore store) {
        this.store = store;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ImportPreview preview(
            UUID workspace,
            Kind kind,
            String namespace,
            byte[] bytes,
            Map<String, String> mapping) {
        store.workspace(workspace, false);
        return evaluate(workspace, kind, namespace(namespace), SourceCsv.read(bytes, kind, mapping))
                .preview();
    }

    @Transactional
    public ImportBatch importFile(
            UUID workspace,
            UUID request,
            Kind kind,
            String rawNamespace,
            String rawFilename,
            byte[] bytes,
            Map<String, String> mapping) {
        String namespace = namespace(rawNamespace);
        String filename = AllocationService.required(rawFilename, 180, "Filename");
        String contents = Fingerprints.sha256(bytes);
        String fingerprint =
                Fingerprints.sha256(
                        store.json.write(
                                List.of(
                                        kind,
                                        namespace,
                                        filename,
                                        contents,
                                        new TreeMap<>(mapping))));
        store.workspace(workspace, true);
        List<String> previous =
                store.jdbc.queryForList(
                        """
                SELECT request_sha256 FROM workspace_import WHERE workspace_id = ? AND id = ?
                """,
                        String.class,
                        workspace,
                        request);
        if (!previous.isEmpty()) {
            AllocationService.sameRequest(previous.getFirst(), fingerprint);
            return store.importBatch(workspace, request);
        }
        Evaluation result =
                evaluate(workspace, kind, namespace, SourceCsv.read(bytes, kind, mapping));
        store.jdbc.update(
                """
                INSERT INTO workspace_import (workspace_id, id, request_sha256, source_namespace, kind,
                                              filename, content_sha256, content, mapping, result)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)
                """,
                workspace,
                request,
                fingerprint,
                namespace,
                kind.name(),
                filename,
                contents,
                bytes,
                store.json.write(result.preview().mapping()),
                store.json.write(result.preview()));
        if (result.preview().valid() && !result.fresh().isEmpty()) {
            store.jdbc.batchUpdate(
                    """
                    INSERT INTO workspace_record (workspace_id, id, import_id, source_namespace, source_id,
                                identifier, kind, source_record, customer_key, invoice_reference, event_date, currency, total_minor)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    result.fresh(),
                    250,
                    (statement, row) -> {
                        statement.setObject(1, workspace);
                        statement.setObject(2, UUID.randomUUID());
                        statement.setObject(3, request);
                        statement.setString(4, namespace);
                        statement.setString(5, row.sourceId());
                        statement.setString(6, row.identifier());
                        statement.setString(7, kind.name());
                        statement.setInt(8, row.record());
                        statement.setString(9, row.facts().customer());
                        statement.setString(10, row.facts().reference());
                        statement.setObject(11, row.facts().date());
                        statement.setString(12, row.facts().currency());
                        statement.setLong(13, row.facts().total());
                    });
            store.assertControls(workspace);
            store.changed(workspace);
        }
        return store.importBatch(workspace, request);
    }

    private Evaluation evaluate(
            UUID workspace, Kind kind, String namespace, SourceCsv.Parsed parsed) {
        Map<String, Facts> known = new HashMap<>();
        if (!parsed.rows().isEmpty()) {
            String[] identifiers =
                    parsed.rows().stream().map(Row::identifier).distinct().toArray(String[]::new);
            store.jdbc.query(
                    """
                    SELECT identifier, customer_key, invoice_reference, event_date, currency, total_minor
                    FROM workspace_record WHERE workspace_id = ? AND kind = ? AND source_namespace = ?
                      AND identifier = ANY (?)
                    """,
                    statement -> {
                        statement.setObject(1, workspace);
                        statement.setString(2, kind.name());
                        statement.setString(3, namespace);
                        statement.setArray(
                                4, statement.getConnection().createArrayOf("text", identifiers));
                    },
                    (ResultSet row) -> {
                        known.put(row.getString("identifier"), facts(row));
                    });
        }
        List<Row> fresh = new ArrayList<>();
        List<ImportIssue> issues = new ArrayList<>(parsed.issues());
        int duplicates = 0;
        for (Row row : parsed.rows()) {
            Facts prior = known.putIfAbsent(row.identifier(), row.facts());
            if (prior == null) {
                fresh.add(row);
            } else if (prior.equals(row.facts())) {
                duplicates++;
            } else {
                issues.add(
                        new ImportIssue(
                                row.record(),
                                "SOURCE_CONFLICT",
                                "A source ID has different financial facts. Resolve the conflict at the source before importing this batch."));
            }
        }
        boolean valid = issues.isEmpty();
        var preview =
                new ImportPreview(
                        parsed.headers(),
                        parsed.mapping(),
                        parsed.sample(),
                        issues.stream()
                                .sorted(java.util.Comparator.comparingInt(ImportIssue::record))
                                .limit(50)
                                .toList(),
                        parsed.records(),
                        valid ? fresh.size() : 0,
                        duplicates,
                        valid);
        return new Evaluation(preview, fresh);
    }

    private static Facts facts(ResultSet row) throws SQLException {
        return new Facts(
                row.getString("customer_key"),
                row.getString("invoice_reference"),
                row.getObject("event_date", LocalDate.class),
                row.getString("currency"),
                row.getLong("total_minor"));
    }

    private static String namespace(String input) {
        String value = SourceCsv.key(input);
        if (value == null || !value.matches("[a-z0-9][a-z0-9._-]{0,79}")) {
            throw ApiException.invalid(
                    "INVALID_NAMESPACE",
                    "Use a source namespace of up to 80 letters, digits, dots, dashes or underscores.");
        }
        return value;
    }

    private record Evaluation(ImportPreview preview, List<Row> fresh) {}
}
