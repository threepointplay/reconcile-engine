package io.reconcile.workspace.finance;

import static io.reconcile.workspace.finance.FinanceStore.uuid;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.finance.FinanceModels.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

@Component
class PaymentReviews {
    private final FinanceStore store;
    private final AllocationService allocations;

    PaymentReviews(FinanceStore store, AllocationService allocations) {
        this.store = store;
        this.allocations = allocations;
    }

    enum Action {
        LEAVE,
        REOPEN
    }

    record Command(UUID requestId, Action action, String token, String actor, String reason) {}

    record Decision(
            UUID id,
            UUID paymentId,
            String sourceId,
            String sourceNamespace,
            String customer,
            String remainingMinor,
            String currency,
            Action action,
            String actor,
            String reason,
            Instant createdAt) {}

    record Context(
            Balance payment,
            String customer,
            int invoices,
            int openInvoices,
            String token,
            Decision reviewed,
            @com.fasterxml.jackson.annotation.JsonIgnore String evidence) {}

    private record Previous(Decision decision, String evidence) {}

    private record Account(String customer, String currency) {}

    private static final String HISTORY =
            """
        FROM workspace_payment_review d JOIN workspace_record p
        ON p.workspace_id=d.workspace_id AND p.id=d.payment_id WHERE d.workspace_id=?
        """;
    private static final String COLUMNS = " d.*, p.source_id, p.source_namespace, p.customer_key ";

    private static Decision decision(ResultSet row, int n) throws SQLException {
        return new Decision(
                uuid(row, "id"),
                uuid(row, "payment_id"),
                row.getString("source_id"),
                row.getString("source_namespace"),
                row.getString("customer_key"),
                row.getString("remaining_minor"),
                row.getString("currency"),
                Action.valueOf(row.getString("action")),
                row.getString("actor"),
                row.getString("reason"),
                row.getTimestamp("created_at").toInstant());
    }

    PageResult<Decision> history(UUID workspace, UUID payment, int page, int size) {
        String from = HISTORY + (payment == null ? "" : " AND d.payment_id=?");
        return store.page(
                "SELECT" + COLUMNS + from,
                "SELECT count(*) " + from,
                "d.sequence DESC",
                page,
                size,
                PaymentReviews::decision,
                payment == null ? new Object[] {workspace} : new Object[] {workspace, payment});
    }

    Decision record(
            UUID workspace, UUID payment, Command command, Supplier<CurrentWork.Snapshot> load) {
        UUID id = AllocationService.requestId(command.requestId());
        String token = AllocationService.required(command.token(), 64, "Review token");
        String actor = AllocationService.required(command.actor(), 120, "Reviewer");
        String reason = AllocationService.required(command.reason(), 2000, "Reason");
        if (command.action() == null)
            throw ApiException.invalid("INVALID_REVIEW", "Choose a payment review action.");
        String hash = allocations.digest(payment, command.action(), token, actor, reason);
        store.workspace(workspace, true);
        var previous =
                store.jdbc.query(
                        "SELECT" + COLUMNS + HISTORY + " AND d.id=?",
                        (row, n) -> {
                            AllocationService.sameRequest(row.getString("request_sha256"), hash);
                            return decision(row, n);
                        },
                        workspace,
                        id);
        if (!previous.isEmpty()) return previous.getFirst();

        // Rebuild under the same workspace lock used by imports, matching and allocations.
        var state = load.get().paymentContexts().get(payment);
        if (state == null
                || !token.equals(state.token())
                || (command.action() == Action.REOPEN) != (state.reviewed() != null))
            throw ApiException.conflict(
                    "STALE_REVIEW",
                    "The payment or its matching options changed. Check the latest balances before deciding.");
        store.assertControls(workspace);
        Balance balance = state.payment();
        store.jdbc.update(
                """
            INSERT INTO workspace_payment_review(workspace_id,id,payment_id,currency,remaining_minor,action,actor,reason,evidence,request_sha256)
            VALUES (?,?,?,?,?,?,?,?,?,?)
            """,
                workspace,
                id,
                payment,
                balance.currency(),
                balance.available(),
                command.action().name(),
                actor,
                reason,
                state.evidence(),
                hash);
        return history(workspace, payment, 0, 1).items().getFirst();
    }

    // An append-only count catches an allocation followed by a reversal to the same amount.
    private Map<UUID, Long> activity(UUID workspace) {
        Map<UUID, Long> changes = new HashMap<>();
        store.jdbc.query(
                """
            SELECT a.payment_id,a.invoice_id,count(*) + count(r.id) AS changes
            FROM workspace_allocation a LEFT JOIN workspace_settlement r
              ON r.workspace_id=a.workspace_id AND r.reverses_id=a.settlement_id
            WHERE a.workspace_id=? GROUP BY a.payment_id,a.invoice_id
            """,
                (ResultSet row) -> {
                    long count = row.getLong("changes");
                    changes.merge(uuid(row, "payment_id"), count, Long::sum);
                    changes.merge(uuid(row, "invoice_id"), count, Long::sum);
                },
                workspace);
        return changes;
    }

    Map<UUID, Context> contexts(
            UUID workspace,
            List<Balance> records,
            Map<UUID, String> customers,
            List<WorkspaceMatcher.ExceptionCase> groups,
            List<CurrentWork.Item> items) {
        Map<UUID, Previous> latest = new HashMap<>();
        store.jdbc.query(
                "SELECT DISTINCT ON(d.payment_id)"
                        + COLUMNS
                        + HISTORY
                        + " ORDER BY d.payment_id,d.sequence DESC",
                (ResultSet row) -> {
                    latest.put(
                            uuid(row, "payment_id"),
                            new Previous(decision(row, 0), row.getString("evidence")));
                },
                workspace);

        var changes = activity(workspace);
        Map<Account, List<Balance>> invoices = new HashMap<>();
        for (var record : records)
            if (record.kind() == Kind.invoice)
                invoices.computeIfAbsent(
                                new Account(record.customer(), record.currency()),
                                ignored -> new ArrayList<>())
                        .add(record);
        record Portfolio(int total, int open, String fingerprint) {}
        Map<Account, Portfolio> portfolios = new HashMap<>();
        Map<UUID, Context> result = new LinkedHashMap<>();
        for (int i = 0; i < groups.size(); i++) {
            var group = groups.get(i);
            boolean eligible = items.get(i).status().equals("ACTIONABLE");
            for (var p : group.records()) {
                if (p.kind() != Kind.payment || p.available() == 0) continue;
                var account =
                        new Account(customers.getOrDefault(p.id(), p.customer()), p.currency());
                var portfolio =
                        portfolios.computeIfAbsent(
                                account,
                                key -> {
                                    var all = invoices.getOrDefault(key, List.of());
                                    var facts =
                                            all.stream()
                                                    .sorted(Comparator.comparing(Balance::id))
                                                    .map(
                                                            b ->
                                                                    List.of(
                                                                            b.id(),
                                                                            b.remainingMinor(),
                                                                            changes.getOrDefault(
                                                                                    b.id(), 0L)))
                                                    .toList();
                                    return new Portfolio(
                                            all.size(),
                                            (int)
                                                    all.stream()
                                                            .filter(b -> b.available() > 0)
                                                            .count(),
                                            allocations.digest(facts));
                                });
                // Use deterministic lines, never run IDs or mutable saved-case status.
                var proposals =
                        group.proposals().stream()
                                .map(WorkspaceMatcher.Proposal::lines)
                                .filter(
                                        lines ->
                                                lines.stream()
                                                        .anyMatch(
                                                                l -> l.paymentId().equals(p.id())))
                                .toList();
                String evidence =
                        allocations.digest(
                                p.id(),
                                p.remainingMinor(),
                                changes.getOrDefault(p.id(), 0L),
                                portfolio.fingerprint(),
                                group.category(),
                                proposals);
                Previous last = latest.get(p.id());
                // Keep the last event identity out of the material comparison.
                String token =
                        eligible
                                ? allocations.digest(
                                        evidence, last == null ? "" : last.decision().id())
                                : null;
                Decision reviewed =
                        eligible
                                        && last != null
                                        && last.decision().action() == Action.LEAVE
                                        && last.evidence().equals(evidence)
                                ? last.decision()
                                : null;
                result.put(
                        p.id(),
                        new Context(
                                p,
                                account.customer(),
                                portfolio.total(),
                                portfolio.open(),
                                token,
                                reviewed,
                                evidence));
            }
        }
        return result;
    }
}
