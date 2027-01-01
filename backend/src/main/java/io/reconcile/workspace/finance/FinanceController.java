package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.finance.FinanceModels.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v4/workspaces")
class FinanceController {
    private final FinanceStore store;
    private final WorkspaceImports imports;
    private final AllocationService allocations;
    private final DemoWorkspace demo;
    private final ObjectMapper mapper;

    FinanceController(
            FinanceStore store,
            WorkspaceImports imports,
            AllocationService allocations,
            DemoWorkspace demo,
            ObjectMapper mapper) {
        this.store = store;
        this.imports = imports;
        this.allocations = allocations;
        this.demo = demo;
        this.mapper = mapper;
    }

    @PostMapping("/demo")
    Workspace demo() {
        return demo.open();
    }

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<Workspace> list(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        return store.page(
                "SELECT * FROM reconciliation_workspace WHERE NOT archived",
                "SELECT count(*) FROM reconciliation_workspace WHERE NOT archived",
                "created_at DESC, id",
                page,
                size,
                FinanceStore::workspace);
    }

    record RecentWorkspace(
            UUID id,
            String name,
            long revision,
            java.time.Instant createdAt,
            java.time.Instant lastActivity,
            boolean sample) {}

    @GetMapping("/recent")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<RecentWorkspace> recent(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "false") boolean archived) {
        String condition = archived ? " WHERE archived" : " WHERE NOT archived";
        return store.page(
                """
SELECT w.*, greatest(w.created_at,
(SELECT max(created_at) FROM workspace_import WHERE workspace_id=w.id),
(SELECT max(created_at) FROM workspace_match_run WHERE workspace_id=w.id),
(SELECT max(created_at) FROM workspace_settlement WHERE workspace_id=w.id),
(SELECT max(created_at) FROM workspace_payment_review WHERE workspace_id=w.id),
(SELECT max(created_at) FROM workspace_review WHERE workspace_id=w.id)) AS last_activity
FROM reconciliation_workspace w
"""
                        + condition,
                "SELECT count(*) FROM reconciliation_workspace" + condition,
                "last_activity DESC, id",
                page,
                25,
                (row, index) -> {
                    var w = FinanceStore.workspace(row, index);
                    return new RecentWorkspace(
                            w.id(),
                            w.name(),
                            w.revision(),
                            w.createdAt(),
                            row.getTimestamp("last_activity").toInstant(),
                            DemoWorkspace.ID.equals(w.id()));
                });
    }

    enum DirectoryAction {
        RENAME,
        ARCHIVE,
        UNARCHIVE
    }

    record DirectoryChange(
            DirectoryAction action, String expectedName, Long revision, String name) {}

    @PostMapping("/{workspace}/directory")
    @Transactional
    void manage(@PathVariable UUID workspace, @RequestBody DirectoryChange change) {
        if (DemoWorkspace.ID.equals(workspace) || change.action() == null) {
            throw ApiException.invalid("INVALID_CHANGE", "Choose one of your own workspaces.");
        }
        String name =
                change.action() == DirectoryAction.RENAME
                        ? AllocationService.required(change.name(), 120, "Workspace name")
                        : change.expectedName();
        // UPDATE takes the same row lock as posting and imports. Recheck the state
        // shown at confirmation without changing the financial revision.
        int updated =
                store.jdbc.update(
                        """
                UPDATE reconciliation_workspace SET name = ?, archived = ?
                WHERE id = ? AND name = ? AND revision = ? AND archived = ?
                """,
                        name,
                        change.action() == DirectoryAction.ARCHIVE,
                        workspace,
                        change.expectedName(),
                        change.revision(),
                        change.action() == DirectoryAction.UNARCHIVE);
        if (updated != 1) {
            throw ApiException.conflict(
                    "WORKSPACE_CHANGED", "This workspace changed. Refresh the list and try again.");
        }
    }

    @PostMapping
    @Transactional
    Workspace create(@RequestBody CreateWorkspace command) {
        UUID id = AllocationService.requestId(command.requestId());
        String name = AllocationService.required(command.name(), 120, "Workspace name");
        store.jdbc.update(
                "INSERT INTO reconciliation_workspace (id, name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING",
                id,
                name);
        Workspace workspace = store.workspace(id, false);
        AllocationService.sameRequest(workspace.name(), name);
        return workspace;
    }

    @GetMapping("/{workspace}")
    Workspace open(@PathVariable UUID workspace) {
        return store.workspace(workspace, false);
    }

    @GetMapping("/{workspace}/sources")
    List<String> sources(@PathVariable UUID workspace) {
        store.workspace(workspace, false);
        return store.jdbc.queryForList(
                "SELECT DISTINCT source_namespace FROM workspace_record WHERE workspace_id=? ORDER BY source_namespace",
                String.class,
                workspace);
    }

    @GetMapping("/{workspace}/payments/{payment}/invoices")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<Balance> eligible(
            @PathVariable UUID workspace,
            @PathVariable UUID payment,
            @RequestParam(defaultValue = "0") @Min(0) int page) {
        store.workspace(workspace, false);
        String from =
                """
            FROM workspace_balance b WHERE b.workspace_id=? AND b.kind='invoice' AND b.remaining_minor>0
              AND EXISTS (SELECT 1 FROM workspace_balance p WHERE p.workspace_id=b.workspace_id
                AND p.id=? AND p.kind='payment' AND p.remaining_minor>0 AND p.currency=b.currency
                AND b.customer_key=COALESCE(p.customer_key,(
                    SELECT i.customer_key FROM workspace_active_allocation a JOIN workspace_record i
                    ON i.workspace_id=a.workspace_id AND i.id=a.invoice_id
                    WHERE a.workspace_id=p.workspace_id AND a.payment_id=p.id LIMIT 1)))
            """;
        return store.page(
                "SELECT b.*, " + FinanceStore.STATUS + " AS status " + from,
                "SELECT count(*) " + from,
                "b.event_date,b.source_id,b.id",
                page,
                25,
                FinanceStore::balance,
                workspace,
                payment);
    }

    @GetMapping("/{workspace}/controls")
    List<Control> controls(@PathVariable UUID workspace) {
        store.workspace(workspace, false);
        return store.controls(workspace);
    }

    @GetMapping("/{workspace}/records")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<Balance> records(
            @PathVariable UUID workspace,
            @RequestParam Kind kind,
            @RequestParam(defaultValue = "") @Size(max = 256) String search,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") @Size(max = 3) String currency,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        store.workspace(workspace, false);
        if (!Set.of(
                        "",
                        "APPLIED",
                        "AVAILABLE",
                        "OUTSTANDING",
                        "UNAPPLIED",
                        "PARTIAL",
                        "SETTLED",
                        "ALLOCATED")
                .contains(status)) {
            throw ApiException.invalid("INVALID_STATUS", "Choose a supported financial status.");
        }
        String query = SourceCsv.key(search);
        return store.records(
                workspace, kind, query == null ? "" : query, status, page, size, currency);
    }

    // Keep the archived record representation unchanged.
    record Register(PageResult<Balance> records, Map<UUID, String> applied) {}

    @GetMapping("/{workspace}/register")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Register register(
            @PathVariable UUID workspace,
            @RequestParam Kind kind,
            @RequestParam(defaultValue = "") @Size(max = 256) String search,
            @RequestParam(defaultValue = "") String status,
            @RequestParam(defaultValue = "") @Size(max = 3) String currency,
            @RequestParam(defaultValue = "0") @Min(0) int page) {
        var result = records(workspace, kind, search, status, currency, page, 25);
        return new Register(
                result,
                result.items().stream()
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        Balance::id, Balance::appliedMinor)));
    }

    @GetMapping("/{workspace}/records/{record}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    RecordDetail record(
            @PathVariable UUID workspace,
            @PathVariable UUID record,
            @RequestParam(defaultValue = "0") @Min(0) int page) {
        Balance balance =
                store.balances(workspace, new UUID[] {record}).stream()
                        .findFirst()
                        .orElseThrow(() -> ApiException.missing("Source record"));
        return new RecordDetail(balance, store.settlements(workspace, record, page, 25));
    }

    @PostMapping(
            path = "/{workspace}/imports/preview",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ImportPreview previewImport(
            @PathVariable UUID workspace,
            @RequestParam Kind kind,
            @RequestParam String namespace,
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "{}") String mapping)
            throws IOException {
        return imports.preview(workspace, kind, namespace, file.getBytes(), mapping(mapping));
    }

    @PostMapping(path = "/{workspace}/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ImportBatch importFile(
            @PathVariable UUID workspace,
            @RequestHeader("Idempotency-Key") UUID request,
            @RequestParam Kind kind,
            @RequestParam String namespace,
            @RequestParam MultipartFile file,
            @RequestParam(defaultValue = "{}") String mapping)
            throws IOException {
        return imports.importFile(
                workspace,
                request,
                kind,
                namespace,
                file.getOriginalFilename(),
                file.getBytes(),
                mapping(mapping));
    }

    @GetMapping("/{workspace}/imports")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<ImportBatch> imports(
            @PathVariable UUID workspace,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        store.workspace(workspace, false);
        return store.imports(workspace, page, size);
    }

    @GetMapping("/{workspace}/imports/{batch}/source")
    ResponseEntity<byte[]> source(@PathVariable UUID workspace, @PathVariable UUID batch) {
        return store
                .jdbc
                .query(
                        "SELECT filename, content FROM workspace_import WHERE workspace_id = ? AND id = ?",
                        (row, position) ->
                                download(
                                        row.getString("filename"),
                                        MediaType.APPLICATION_OCTET_STREAM,
                                        row.getBytes("content")),
                        workspace,
                        batch)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.missing("Import batch"));
    }

    @PostMapping("/{workspace}/allocations/balances")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<Balance> selectedBalances(
            @PathVariable UUID workspace,
            @RequestBody @Size(min = 1, max = 400) List<UUID> records) {
        store.workspace(workspace, false);
        return store.balances(workspace, records.toArray(UUID[]::new));
    }

    @PostMapping("/{workspace}/allocations/preview")
    AllocationPreview preview(
            @PathVariable UUID workspace, @RequestBody List<AllocationLine> lines) {
        return allocations.preview(workspace, lines);
    }

    @PostMapping("/{workspace}/allocations")
    Settlement allocate(@PathVariable UUID workspace, @RequestBody AllocationCommand command) {
        return allocations.manual(workspace, command);
    }

    @GetMapping("/{workspace}/allocations/{settlement}/reverse/preview")
    AllocationPreview previewReversal(@PathVariable UUID workspace, @PathVariable UUID settlement) {
        return allocations.previewReversal(workspace, settlement);
    }

    @PostMapping("/{workspace}/allocations/{settlement}/reverse")
    Settlement reverse(
            @PathVariable UUID workspace,
            @PathVariable UUID settlement,
            @RequestBody ReversalCommand command) {
        return allocations.reverse(workspace, settlement, command);
    }

    @GetMapping("/{workspace}/allocations")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<Settlement> settlements(
            @PathVariable UUID workspace,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        store.workspace(workspace, false);
        return store.settlements(workspace, null, page, size);
    }

    private Map<String, String> mapping(String value) {
        try {
            Map<String, String> parsed = mapper.readValue(value, new TypeReference<>() {});
            if (parsed != null) return parsed;
        } catch (JacksonException error) {
            throw ApiException.invalid("INVALID_MAPPING", "Send the CSV mapping as a JSON object.");
        }
        throw ApiException.invalid("INVALID_MAPPING", "Send the CSV mapping as a JSON object.");
    }

    static ResponseEntity<byte[]> download(String name, MediaType type, byte[] content) {
        return ResponseEntity.ok()
                .contentType(type)
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(name, StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(content);
    }
}
