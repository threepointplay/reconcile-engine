package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.finance.FinanceModels.*;
import io.reconcile.workspace.persistence.Fingerprints;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class AllocationService {
    private static final int MAX_LINES = 200;
    private final FinanceStore store;

    AllocationService(FinanceStore store) {
        this.store = store;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AllocationPreview preview(UUID id, List<AllocationLine> lines) {
        Workspace workspace = store.workspace(id, false);
        var edges = normalize(lines);
        return new AllocationPreview(
                workspace.revision(), validate(id, edges).changes(), reviewVersion(id, edges));
    }

    private long reviewVersion(UUID id, List<Edge> edges) {
        var payments = edges.stream().map(Edge::payment).distinct().toArray(UUID[]::new);
        return store.jdbc
                .query(
                        "SELECT COALESCE(max(sequence),0) FROM workspace_payment_review WHERE workspace_id=? AND payment_id=ANY(?)",
                        statement -> {
                            statement.setObject(1, id);
                            statement.setArray(
                                    2, statement.getConnection().createArrayOf("uuid", payments));
                        },
                        (row, n) -> row.getLong(1))
                .getFirst();
    }

    void requireFreshReview(UUID id, List<Edge> edges, Long version) {
        if (reviewVersion(id, edges) != (version == null ? 0L : version))
            throw ApiException.conflict(
                    "STALE_PREVIEW",
                    "A payment review changed. Check the balances and preview again.");
    }

    @Transactional
    public Settlement manual(UUID id, AllocationCommand command) {
        UUID request = requestId(command.requestId());
        String actor = required(command.actor(), 120, "Actor");
        String reason = required(command.reason(), 2000, "Reason");
        if (command.expectedRevision() == null || command.expectedRevision() < 0) {
            throw ApiException.invalid(
                    "PREVIEW_REQUIRED", "Preview the allocations before confirming them.");
        }
        List<Edge> lines = normalize(command.lines());
        String hash = digest("MANUAL", command.expectedRevision(), actor, reason, lines);
        UUID origin = command.sourceExceptionId();
        if (origin != null) hash = digest(hash, origin);
        if (command.paymentReviewVersion() != null)
            hash = digest(hash, command.paymentReviewVersion());
        Workspace workspace = store.workspace(id, true);
        if (replayed(id, request, hash)) return store.settlement(id, request);
        if (workspace.revision() != command.expectedRevision()) {
            throw ApiException.conflict(
                    "STALE_PREVIEW",
                    "The workspace changed. Review a new preview before confirming.");
        }
        requireFreshReview(id, lines, command.paymentReviewVersion());
        if (origin != null) {
            var related =
                    store.jdbc.queryForList(
                            """
                    SELECT (record->>'id')::uuid FROM workspace_exception e,
                        LATERAL jsonb_array_elements(e.related) record
                    WHERE e.workspace_id = ? AND e.id = ?
                    """,
                            UUID.class,
                            id,
                            origin);
            if (lines.stream()
                    .noneMatch(
                            line ->
                                    related.contains(line.payment())
                                            || related.contains(line.invoice()))) {
                throw ApiException.invalid(
                        "INVALID_ORIGIN",
                        "Select a record from this case or start a separate allocation.");
            }
        }
        post(id, request, "MANUAL", hash, actor, reason, lines, origin);
        return store.settlement(id, request);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AllocationPreview previewReversal(UUID workspace, UUID original) {
        var revision = store.workspace(workspace, false).revision();
        var restored = new LinkedHashMap<UUID, Long>();
        for (var line : active(workspace, original).lines()) {
            long amount = Long.parseLong(line.amountMinor());
            add(restored, line.paymentId(), amount);
            add(restored, line.invoiceId(), amount);
        }
        var changes = new ArrayList<BalanceChange>();
        for (var balance : store.balances(workspace, restored.keySet().toArray(UUID[]::new))) {
            long after = Math.addExact(balance.available(), restored.get(balance.id()));
            changes.add(
                    new BalanceChange(
                            balance.id(),
                            balance.kind(),
                            balance.sourceId(),
                            balance.currency(),
                            balance.remainingMinor(),
                            Long.toString(after)));
        }
        return new AllocationPreview(revision, changes, 0);
    }

    private Settlement active(UUID workspace, UUID original) {
        Settlement target = store.settlement(workspace, original);
        if (target.reversesId() != null || target.reversedBy() != null) {
            throw ApiException.conflict(
                    "ALREADY_REVERSED", "Only an active allocation group can be reversed.");
        }
        return target;
    }

    @Transactional
    public Settlement reverse(UUID workspace, UUID original, ReversalCommand command) {
        UUID request = requestId(command.requestId());
        String actor = required(command.actor(), 120, "Actor");
        String reason = required(command.reason(), 2000, "Reason");
        String hash = digest("REVERSE", original, actor, reason);
        if (command.expectedRevision() != null) hash = digest(hash, command.expectedRevision());
        var current = store.workspace(workspace, true);
        if (replayed(workspace, request, hash)) return store.settlement(workspace, request);
        if (command.expectedRevision() != null
                && current.revision() != command.expectedRevision()) {
            throw ApiException.conflict(
                    "STALE_PREVIEW", "Balances changed. Preview the whole reversal again.");
        }
        Settlement target = active(workspace, original);
        store.jdbc.update(
                """
                INSERT INTO workspace_settlement (workspace_id, id, request_sha256, type, actor, reason, reverses_id, original_type)
                VALUES (?, ?, ?, 'REVERSE', ?, ?, ?, ?)
                """,
                workspace,
                request,
                hash,
                actor,
                reason,
                original,
                target.type());
        store.assertControls(workspace);
        store.changed(workspace);
        return store.settlement(workspace, request);
    }

    /** The caller acquires the workspace write lock before posting any group. */
    void post(
            UUID workspace,
            UUID operation,
            String type,
            String hash,
            String actor,
            String reason,
            List<Edge> lines,
            UUID origin) {
        Checked checked = validate(workspace, lines);
        store.jdbc.update(
                """
                INSERT INTO workspace_settlement (workspace_id, id, request_sha256, type, actor, reason, source_exception_id)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                workspace,
                operation,
                hash,
                type,
                actor,
                reason,
                origin);
        insertEdges(
                workspace,
                type,
                checked,
                lines.stream().map(line -> new Posting(operation, line)).toList());
        store.assertControls(workspace);
        store.changed(workspace);
    }

    List<UUID> postAutomatic(UUID workspace, List<WorkspaceMatcher.Proposal> proposals) {
        if (proposals.isEmpty()) return List.of();
        List<Edge> edges =
                proposals.stream().flatMap(proposal -> proposal.edges().stream()).toList();
        Checked checked = validate(workspace, edges);
        record Operation(UUID id, WorkspaceMatcher.Proposal proposal) {}
        List<Operation> operations =
                proposals.stream()
                        .map(proposal -> new Operation(UUID.randomUUID(), proposal))
                        .toList();
        store.jdbc.batchUpdate(
                """
                INSERT INTO workspace_settlement (workspace_id, id, request_sha256, type, actor, reason)
                VALUES (?, ?, ?, 'AUTOMATIC', 'reconciliation-engine', ?)
                """,
                operations,
                MAX_LINES,
                (statement, operation) -> {
                    statement.setObject(1, workspace);
                    statement.setObject(2, operation.id());
                    statement.setString(3, digest(operation.proposal().edges()));
                    statement.setString(4, operation.proposal().evidence());
                });
        insertEdges(
                workspace,
                "AUTOMATIC",
                checked,
                operations.stream()
                        .flatMap(
                                operation ->
                                        operation.proposal().edges().stream()
                                                .map(edge -> new Posting(operation.id(), edge)))
                        .toList());
        store.assertControls(workspace);
        store.changed(workspace);
        return operations.stream().map(Operation::id).toList();
    }

    private void insertEdges(UUID workspace, String type, Checked checked, List<Posting> lines) {
        store.jdbc.batchUpdate(
                """
                INSERT INTO workspace_allocation (workspace_id, settlement_id, settlement_type, payment_id,
                                                  invoice_id, amount_minor, currency) VALUES (?, ?, ?, ?, ?, ?, ?)
                """,
                lines,
                MAX_LINES,
                (statement, posting) -> {
                    Edge line = posting.edge();
                    statement.setObject(1, workspace);
                    statement.setObject(2, posting.settlement());
                    statement.setString(3, type);
                    statement.setObject(4, line.payment());
                    statement.setObject(5, line.invoice());
                    statement.setLong(6, line.amount());
                    statement.setString(7, checked.accounts().get(line.payment()).currency());
                });
    }

    private Checked validate(UUID workspace, List<Edge> lines) {
        Set<Pair> pairs = new HashSet<>();
        Map<UUID, Long> used = new LinkedHashMap<>();
        for (Edge edge : lines) {
            if (!pairs.add(new Pair(edge.payment(), edge.invoice()))) {
                throw ApiException.invalid(
                        "DUPLICATE_ALLOCATION",
                        "Combine duplicate payment and invoice pairs into one line.");
            }
            add(used, edge.payment(), edge.amount());
            add(used, edge.invoice(), edge.amount());
        }
        Map<UUID, Balance> accounts = new HashMap<>();
        for (Balance balance : store.balances(workspace, used.keySet().toArray(UUID[]::new))) {
            accounts.put(balance.id(), balance);
        }
        Map<UUID, String> customerByPayment = new HashMap<>();
        UUID[] payments = lines.stream().map(Edge::payment).distinct().toArray(UUID[]::new);
        store.jdbc.query(
                """
                SELECT DISTINCT a.payment_id, r.customer_key FROM workspace_active_allocation a
                JOIN workspace_record r ON r.workspace_id = a.workspace_id AND r.id = a.invoice_id
                WHERE a.workspace_id = ? AND a.payment_id = ANY (?)
                """,
                statement -> {
                    statement.setObject(1, workspace);
                    statement.setArray(
                            2, statement.getConnection().createArrayOf("uuid", payments));
                },
                (java.sql.ResultSet row) -> {
                    customerByPayment.put(
                            row.getObject("payment_id", UUID.class), row.getString("customer_key"));
                });
        for (Edge edge : lines) {
            Balance payment = accounts.get(edge.payment());
            Balance invoice = accounts.get(edge.invoice());
            if (payment == null
                    || invoice == null
                    || payment.kind() != Kind.payment
                    || invoice.kind() != Kind.invoice) {
                throw ApiException.invalid(
                        "INVALID_ENDPOINT",
                        "Select payment and invoice records in this workspace.");
            }
            if (!payment.currency().equals(invoice.currency())) {
                throw ApiException.invalid(
                        "CURRENCY_MISMATCH", "Payment and invoice currencies must match.");
            }
            String previouslyAllocated =
                    customerByPayment.putIfAbsent(payment.id(), invoice.customer());
            if ((payment.customer() != null && !payment.customer().equals(invoice.customer()))
                    || (previouslyAllocated != null
                            && !previouslyAllocated.equals(invoice.customer()))) {
                throw ApiException.invalid(
                        "CUSTOMER_MISMATCH",
                        "The payment and invoice specify different customers.");
            }
        }
        List<BalanceChange> changes = new ArrayList<>();
        for (var entry : used.entrySet()) {
            Balance balance = accounts.get(entry.getKey());
            long after = balance.available() - entry.getValue();
            if (after < 0) throw insufficient();
            changes.add(
                    new BalanceChange(
                            balance.id(),
                            balance.kind(),
                            balance.sourceId(),
                            balance.currency(),
                            balance.remainingMinor(),
                            Long.toString(after)));
        }
        return new Checked(accounts, changes);
    }

    private static void add(Map<UUID, Long> used, UUID id, long amount) {
        try {
            used.merge(id, amount, Math::addExact);
        } catch (ArithmeticException error) {
            throw insufficient();
        }
    }

    private static ApiException insufficient() {
        return ApiException.conflict(
                "INSUFFICIENT_BALANCE",
                "The group exceeds an available payment or outstanding invoice balance.");
    }

    static List<Edge> normalize(List<AllocationLine> lines) {
        if (lines == null || lines.isEmpty() || lines.size() > MAX_LINES) {
            throw ApiException.invalid(
                    "INVALID_ALLOCATION", "Enter between 1 and 200 allocation lines.");
        }
        return lines.stream()
                .map(
                        line -> {
                            if (line == null
                                    || line.paymentId() == null
                                    || line.invoiceId() == null) {
                                throw ApiException.invalid(
                                        "INVALID_ENDPOINT",
                                        "Choose a payment and invoice for each line.");
                            }
                            try {
                                if (line.amountMinor() == null
                                        || !line.amountMinor().matches("[1-9][0-9]{0,18}"))
                                    throw new NumberFormatException();
                                return new Edge(
                                        line.paymentId(),
                                        line.invoiceId(),
                                        Long.parseLong(line.amountMinor()));
                            } catch (NumberFormatException error) {
                                throw ApiException.invalid(
                                        "INVALID_AMOUNT",
                                        "Enter a positive integer number of minor units in the supported range.");
                            }
                        })
                .sorted(Comparator.comparing(Edge::payment).thenComparing(Edge::invoice))
                .toList();
    }

    private boolean replayed(UUID workspace, UUID request, String hash) {
        List<String> stored =
                store.jdbc.queryForList(
                        """
                SELECT request_sha256 FROM workspace_settlement WHERE workspace_id = ? AND id = ?
                """,
                        String.class,
                        workspace,
                        request);
        if (stored.isEmpty()) return false;
        sameRequest(stored.getFirst(), hash);
        return true;
    }

    String digest(Object... values) {
        return Fingerprints.sha256(store.json.write(List.of(values)));
    }

    static void sameRequest(String previous, String current) {
        if (!previous.equals(current))
            throw ApiException.conflict(
                    "REQUEST_CONFLICT", "This request ID already identifies a different command.");
    }

    static UUID requestId(UUID value) {
        if (value == null)
            throw ApiException.invalid(
                    "REQUEST_ID_REQUIRED", "Supply a request ID for this operation.");
        return value;
    }

    static String required(String value, int max, String name) {
        if (value == null
                || value.isBlank()
                || value.strip().length() > max
                || value.indexOf('\0') >= 0) {
            throw ApiException.invalid(
                    "INVALID_FIELD",
                    name + " is required and must be at most " + max + " characters.");
        }
        return value.strip();
    }

    record Edge(UUID payment, UUID invoice, long amount) {}

    private record Posting(UUID settlement, Edge edge) {}

    private record Pair(UUID payment, UUID invoice) {}

    private record Checked(Map<UUID, Balance> accounts, List<BalanceChange> changes) {}
}
