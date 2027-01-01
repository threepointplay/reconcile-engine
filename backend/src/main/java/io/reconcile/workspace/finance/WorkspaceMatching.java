package io.reconcile.workspace.finance;

import static io.reconcile.workspace.finance.FinanceStore.uuid;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.finance.FinanceModels.Balance;
import io.reconcile.workspace.finance.FinanceModels.Kind;
import io.reconcile.workspace.finance.MatchingModels.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
class WorkspaceMatching {
    static final int RECORD_LIMIT = 20_000;
    private final FinanceStore store;
    private final AllocationService allocations;
    private final ObjectMapper mapper;

    WorkspaceMatching(FinanceStore store, AllocationService allocations, ObjectMapper mapper) {
        this.store = store;
        this.allocations = allocations;
        this.mapper = mapper;
    }

    @Transactional
    public MatchRun run(UUID workspace, RunCommand command) {
        UUID id = AllocationService.requestId(command.requestId());
        Integer window = command.windowDays();
        if (window == null || window < 0 || window > 365) {
            throw ApiException.invalid(
                    "INVALID_DATE_WINDOW", "Choose a date window between 0 and 365 days.");
        }
        String hash = allocations.digest(window, command.autoReferences());
        long before = store.workspace(workspace, true).revision();
        List<String> previous =
                store.jdbc.queryForList(
                        "SELECT request_sha256 FROM workspace_match_run WHERE workspace_id = ? AND id = ?",
                        String.class,
                        workspace,
                        id);
        if (!previous.isEmpty()) {
            AllocationService.sameRequest(previous.getFirst(), hash);
            return getRun(workspace, id);
        }
        List<Balance> records =
                store.jdbc.query(
                        "SELECT *, "
                                + FinanceStore.STATUS
                                + " AS status FROM workspace_balance "
                                + "WHERE workspace_id = ? AND remaining_minor > 0 ORDER BY id LIMIT ?",
                        FinanceStore::balance,
                        workspace,
                        RECORD_LIMIT + 1);
        if (records.isEmpty() && store.controls(workspace).isEmpty()) {
            throw ApiException.invalid(
                    "EMPTY_WORKSPACE",
                    "Import invoices or payments before running reconciliation.");
        }
        boolean limited = records.size() > RECORD_LIMIT;
        if (!limited) records.addAll(closedReferences(workspace, records));
        WorkspaceMatcher.Result result =
                limited
                        ? new WorkspaceMatcher.Result(
                                List.of(),
                                List.of(
                                        new WorkspaceMatcher.ExceptionCase(
                                                "SEARCH_LIMIT",
                                                "This workspace exceeds the open-record search limit. Use manual allocations to reduce the outstanding queue.",
                                                List.of(),
                                                List.of())))
                        : WorkspaceMatcher.match(
                                records,
                                allocatedCustomers(workspace),
                                reviewOnlyPayments(workspace),
                                window,
                                command.autoReferences());
        List<UUID> posted = allocations.postAutomatic(workspace, result.automatic());
        long after = store.workspace(workspace, false).revision();
        Snapshot snapshot =
                new Snapshot(
                        limited ? 0 : records.size(),
                        posted.size(),
                        result.automatic().stream()
                                .mapToInt(proposal -> proposal.edges().size())
                                .sum(),
                        result.exceptions().size(),
                        limited,
                        store.controls(workspace));
        store.jdbc.update(
                """
                INSERT INTO workspace_match_run (workspace_id, id, request_sha256, window_days, auto_references,
                                                 starting_revision, ending_revision, snapshot)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """,
                workspace,
                id,
                hash,
                window,
                command.autoReferences(),
                before,
                after,
                store.json.write(snapshot));
        store.jdbc.batchUpdate(
                "INSERT INTO workspace_match_settlement (workspace_id, run_id, settlement_id) VALUES (?, ?, ?)",
                posted,
                250,
                (statement, settlement) -> {
                    statement.setObject(1, workspace);
                    statement.setObject(2, id);
                    statement.setObject(3, settlement);
                });
        saveExceptions(workspace, id, result.exceptions());
        return getRun(workspace, id);
    }

    private List<Balance> closedReferences(UUID workspace, List<Balance> open) {
        UUID[] payments =
                open.stream()
                        .filter(
                                record ->
                                        record.kind() == Kind.payment && record.reference() != null)
                        .map(Balance::id)
                        .toArray(UUID[]::new);
        if (payments.length == 0) return List.of();
        // Whole identifiers take precedence over semicolon-separated references, even when closed.
        return store.jdbc.query(
                "SELECT b.*, "
                        + FinanceStore.STATUS
                        + " AS status "
                        + """
                FROM workspace_balance b JOIN (
                    SELECT DISTINCT i.id FROM workspace_record p JOIN workspace_record i
                      ON i.workspace_id = p.workspace_id AND i.source_namespace = p.source_namespace
                     AND i.kind = 'invoice' AND i.identifier = p.invoice_reference
                    WHERE p.workspace_id = ? AND p.id = ANY (?)
                ) target ON target.id = b.id WHERE b.workspace_id = ? AND b.remaining_minor = 0
                """,
                statement -> {
                    statement.setObject(1, workspace);
                    statement.setArray(
                            2, statement.getConnection().createArrayOf("uuid", payments));
                    statement.setObject(3, workspace);
                },
                FinanceStore::balance);
    }

    Map<UUID, String> allocatedCustomers(UUID workspace) {
        Map<UUID, String> customers = new HashMap<>();
        store.jdbc.query(
                """
                SELECT DISTINCT a.payment_id, r.customer_key FROM workspace_active_allocation a
                JOIN workspace_record r ON r.workspace_id = a.workspace_id AND r.id = a.invoice_id
                WHERE a.workspace_id = ?
                """,
                (ResultSet row) -> {
                    customers.put(uuid(row, "payment_id"), row.getString("customer_key"));
                },
                workspace);
        return customers;
    }

    Set<UUID> reviewOnlyPayments(UUID workspace) {
        return store
                .jdbc
                .query(
                        """
                SELECT DISTINCT a.payment_id FROM workspace_settlement s
                JOIN workspace_allocation a ON a.workspace_id = s.workspace_id AND a.settlement_id = s.reverses_id
                WHERE s.workspace_id = ?
                UNION
                SELECT (line->>'paymentId')::uuid AS payment_id FROM workspace_review r
                JOIN workspace_proposal p ON p.workspace_id = r.workspace_id AND p.exception_id = r.exception_id AND p.id = r.proposal_id
                CROSS JOIN LATERAL jsonb_array_elements(p.lines) AS line
                WHERE r.workspace_id = ? AND r.action = 'REJECT'
                UNION SELECT payment_id FROM workspace_payment_review WHERE workspace_id=?
                """,
                        (row, position) -> uuid(row, "payment_id"),
                        workspace,
                        workspace,
                        workspace)
                .stream()
                .collect(Collectors.toSet());
    }

    private void saveExceptions(
            UUID workspace, UUID run, List<WorkspaceMatcher.ExceptionCase> candidates) {
        record Candidate(UUID id, WorkspaceMatcher.ExceptionCase value) {}
        record Ranked(UUID exception, WorkspaceMatcher.Proposal proposal, int rank) {}
        List<Candidate> cases =
                candidates.stream().map(value -> new Candidate(UUID.randomUUID(), value)).toList();
        store.jdbc.batchUpdate(
                """
                INSERT INTO workspace_exception (workspace_id, run_id, id, category, message, related)
                VALUES (?, ?, ?, ?, ?, ?::jsonb)
                """,
                cases,
                250,
                (statement, item) -> {
                    statement.setObject(1, workspace);
                    statement.setObject(2, run);
                    statement.setObject(3, item.id());
                    statement.setString(4, item.value().category());
                    statement.setString(5, item.value().message());
                    statement.setString(6, store.json.write(item.value().records()));
                });
        List<Ranked> proposals = new ArrayList<>();
        for (Candidate item : cases) {
            int rank = 0;
            for (var proposal : item.value().proposals())
                proposals.add(new Ranked(item.id(), proposal, ++rank));
        }
        store.jdbc.batchUpdate(
                """
                INSERT INTO workspace_proposal (workspace_id, exception_id, id, evidence, position, lines)
                VALUES (?, ?, ?, ?, ?, ?::jsonb)
                """,
                proposals,
                250,
                (statement, proposal) -> {
                    statement.setObject(1, workspace);
                    statement.setObject(2, proposal.exception());
                    statement.setObject(3, UUID.randomUUID());
                    statement.setString(4, proposal.proposal().evidence());
                    statement.setInt(5, proposal.rank());
                    statement.setString(6, store.json.write(proposal.proposal().lines()));
                });
    }

    @Transactional
    public Decision review(UUID workspace, UUID exception, ReviewCommand command) {
        UUID request = AllocationService.requestId(command.requestId());
        Action action = command.action();
        if (action == null || (action == Action.DISMISS) != (command.proposalId() == null)) {
            throw ApiException.invalid(
                    "INVALID_REVIEW", "Choose a review action and an applicable proposal.");
        }
        String actor = AllocationService.required(command.actor(), 120, "Actor");
        String reason = AllocationService.required(command.reason(), 2000, "Reason");
        String hash =
                allocations.digest(
                        exception,
                        action,
                        String.valueOf(command.proposalId()),
                        String.valueOf(command.expectedRevision()),
                        actor,
                        reason);
        if (command.paymentReviewVersion() != null)
            hash = allocations.digest(hash, command.paymentReviewVersion());
        long revision = store.workspace(workspace, true).revision();
        var previous =
                store.jdbc.queryForList(
                        "SELECT request_sha256 FROM workspace_review WHERE workspace_id = ? AND id = ?",
                        String.class,
                        workspace,
                        request);
        if (!previous.isEmpty()) {
            AllocationService.sameRequest(previous.getFirst(), hash);
            return decision(workspace, request);
        }
        ExceptionCase item = getException(workspace, exception);
        if (!item.reviewState().equals("OPEN"))
            throw ApiException.conflict(
                    "REVIEW_CLOSED", "This case already has a final review decision.");
        Proposal proposal =
                action == Action.DISMISS
                        ? null
                        : item.proposals().stream()
                                .filter(candidate -> candidate.id().equals(command.proposalId()))
                                .findFirst()
                                .orElseThrow(() -> ApiException.missing("Allocation proposal"));
        if (proposal != null && proposal.decision() != null)
            throw ApiException.conflict(
                    "PROPOSAL_REVIEWED", "This proposal already has a decision.");
        UUID settlement = null;
        String state = "DISMISSED";
        if (action == Action.CONFIRM) {
            if (command.expectedRevision() == null || command.expectedRevision() != revision) {
                throw ApiException.conflict(
                        "STALE_PREVIEW",
                        "Review a current balance preview before confirming the proposal.");
            }
            allocations.requireFreshReview(
                    workspace,
                    AllocationService.normalize(proposal.lines()),
                    command.paymentReviewVersion());
            settlement = UUID.randomUUID();
            allocations.post(
                    workspace,
                    settlement,
                    "CONFIRM",
                    hash,
                    actor,
                    reason,
                    AllocationService.normalize(proposal.lines()),
                    null);
            state = "CONFIRMED";
        } else if (action == Action.REJECT) {
            state =
                    item.proposals().stream()
                                            .filter(candidate -> candidate.decision() == null)
                                            .count()
                                    == 1
                            ? "REJECTED"
                            : "OPEN";
        }
        store.jdbc.update(
                """
                INSERT INTO workspace_review (workspace_id, exception_id, id, proposal_id, settlement_id, request_sha256,
                                              action, actor, reason, resulting_state)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                workspace,
                exception,
                request,
                command.proposalId(),
                settlement,
                hash,
                action.name(),
                actor,
                reason,
                state);
        store.jdbc.update(
                "UPDATE workspace_exception SET review_state = ? WHERE workspace_id = ? AND id = ?",
                state,
                workspace,
                exception);
        return decision(workspace, request);
    }

    private Decision decision(UUID workspace, UUID request) {
        return store.jdbc.queryForObject(
                "SELECT * FROM workspace_review WHERE workspace_id = ? AND id = ?",
                WorkspaceMatching::decision,
                workspace,
                request);
    }

    PageResult<Decision> decisions(UUID workspace, int page, int size) {
        String where = " FROM workspace_review WHERE workspace_id = ?";
        return store.page(
                "SELECT *" + where,
                "SELECT count(*)" + where,
                "created_at DESC, id",
                page,
                size,
                WorkspaceMatching::decision,
                workspace);
    }

    private static Decision decision(ResultSet row, int position) throws SQLException {
        return new Decision(
                uuid(row, "id"),
                uuid(row, "exception_id"),
                uuid(row, "proposal_id"),
                uuid(row, "settlement_id"),
                Action.valueOf(row.getString("action")),
                row.getString("actor"),
                row.getString("reason"),
                row.getString("resulting_state"),
                row.getTimestamp("created_at").toInstant());
    }

    MatchRun getRun(UUID workspace, UUID run) {
        return store
                .jdbc
                .query(
                        "SELECT * FROM workspace_match_run WHERE workspace_id = ? AND id = ?",
                        this::runRow,
                        workspace,
                        run)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.missing("Reconciliation run"));
    }

    PageResult<MatchRun> runs(UUID workspace, int page, int size) {
        String where = " FROM workspace_match_run WHERE workspace_id = ?";
        return store.page(
                "SELECT *" + where,
                "SELECT count(*)" + where,
                "created_at DESC, id",
                page,
                size,
                this::runRow,
                workspace);
    }

    private MatchRun runRow(ResultSet row, int position) throws SQLException {
        return new MatchRun(
                uuid(row, "id"),
                row.getTimestamp("created_at").toInstant(),
                row.getInt("window_days"),
                row.getBoolean("auto_references"),
                row.getLong("starting_revision"),
                row.getLong("ending_revision"),
                mapper.treeToValue(store.json.read(row.getString("snapshot")), Snapshot.class));
    }

    private static final String EXCEPTIONS =
            """
            SELECT e.*, COALESCE((SELECT jsonb_agg(jsonb_build_object('id', p.id, 'evidence', p.evidence, 'lines', p.lines,
                                      'decision', r.action) ORDER BY p.position)
                FROM workspace_proposal p LEFT JOIN workspace_review r
                  ON r.workspace_id = p.workspace_id AND r.exception_id = p.exception_id AND r.proposal_id = p.id
                WHERE p.workspace_id = e.workspace_id AND p.exception_id = e.id), '[]'::jsonb) AS proposals
            FROM workspace_exception e
            """;

    List<ExceptionCase> runEvidence(UUID workspace, UUID run) {
        return store.jdbc.query(
                EXCEPTIONS + " WHERE e.workspace_id = ? AND e.run_id = ?",
                this::exceptionRow,
                workspace,
                run);
    }

    ExceptionCase getException(UUID workspace, UUID exception) {
        return store
                .jdbc
                .query(
                        EXCEPTIONS + " WHERE e.workspace_id = ? AND e.id = ?",
                        this::exceptionRow,
                        workspace,
                        exception)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiException.missing("Exception"));
    }

    PageResult<ExceptionCase> exceptions(
            UUID workspace, UUID run, String state, String search, int page, int size) {
        getRun(workspace, run);
        String where =
                """
                WHERE e.workspace_id = ? AND e.run_id = ? AND (e.review_state = ? OR ? = '')
                  AND (? = '' OR strpos(lower(e.category), lower(?)) > 0 OR EXISTS (
                      SELECT 1 FROM jsonb_array_elements(e.related) r
                      WHERE strpos(lower(r->>'sourceId'), lower(?)) > 0))
                """;
        return store.page(
                EXCEPTIONS + where,
                "SELECT count(*) FROM workspace_exception e " + where,
                "e.created_at, e.id",
                page,
                size,
                this::exceptionRow,
                workspace,
                run,
                state,
                state,
                search,
                search,
                search);
    }

    private ExceptionCase exceptionRow(ResultSet row, int position) throws SQLException {
        List<Balance> records =
                mapper.readerForListOf(Balance.class).readValue(row.getString("related"));
        List<Proposal> proposals =
                mapper.readerForListOf(Proposal.class).readValue(row.getString("proposals"));
        return new ExceptionCase(
                uuid(row, "id"),
                uuid(row, "run_id"),
                row.getString("category"),
                row.getString("message"),
                row.getString("review_state"),
                records,
                proposals);
    }
}
