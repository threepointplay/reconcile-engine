package io.reconcile.workspace.finance;

import io.reconcile.workspace.finance.FinanceModels.*;
import io.reconcile.workspace.finance.MatchingModels.*;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CurrentWork {
    private final FinanceStore store;
    private final WorkspaceMatching matching;
    private final PaymentReviews payments;

    CurrentWork(FinanceStore store, WorkspaceMatching matching, PaymentReviews payments) {
        this.payments = payments;
        this.store = store;
        this.matching = matching;
    }

    record Snapshot(
            int version,
            UUID workspaceId,
            Instant asOf,
            long revision,
            long imports,
            long reviews,
            UUID latestRunId,
            Long endingRevision,
            String runCoverage,
            int windowDays,
            String assessment,
            List<Progress> progress,
            Counts counts,
            List<Item> conditions,
            boolean newRecordsSinceRun,
            Boolean latestAutoReferences,
            List<AutomaticAmount> latestAutomaticAmounts,
            Map<UUID, PaymentReviews.Context> paymentContexts,
            boolean reviewComplete) {}

    record AutomaticAmount(String currency, String amountMinor) {}

    record Progress(
            Control control,
            Map<String, Long> payments,
            Map<String, Long> invoices,
            Counts counts) {}

    record Counts(
            int total, int actionable, int blocked, int unassessed, Map<String, Long> categories) {}

    record Item(
            UUID id,
            String category,
            String message,
            String status,
            String currency,
            List<Balance> related,
            List<Proposal> proposals,
            UUID sourceExceptionId,
            UUID runId,
            String reviewState) {}

    @Transactional
    public PaymentReviews.Decision decide(
            UUID workspace, UUID payment, PaymentReviews.Command command) {
        return payments.record(workspace, payment, command, () -> read(workspace));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Snapshot read(UUID id) {
        Workspace workspace = store.workspace(id, false);
        Instant asOf =
                store.jdbc
                        .queryForObject("SELECT transaction_timestamp()", java.sql.Timestamp.class)
                        .toInstant();
        MatchRun run = matching.runs(id, 0, 1).items().stream().findFirst().orElse(null);
        int window = run == null ? 30 : run.windowDays();
        var records =
                store.jdbc.query(
                        "SELECT *, "
                                + FinanceStore.STATUS
                                + " AS status FROM workspace_balance WHERE workspace_id = ?",
                        FinanceStore::balance,
                        id);
        boolean limited =
                records.stream().filter(record -> record.available() > 0).count()
                        > WorkspaceMatching.RECORD_LIMIT;
        var customers = matching.allocatedCustomers(id);
        var groups =
                WorkspaceMatcher.current(
                        records,
                        customers,
                        matching.reviewOnlyPayments(id),
                        window,
                        appliedInvoices(id),
                        limited);
        Map<UUID, ExceptionCase> evidence = new HashMap<>();
        if (run != null) {
            for (var original : matching.runEvidence(id, run.id())) {
                for (var record : original.related()) {
                    if (record.kind() == Kind.payment) evidence.put(record.id(), original);
                }
            }
        }
        List<Item> items = new ArrayList<>();
        for (var group : groups) items.add(condition(group, evidence));
        var contexts = payments.contexts(id, records, customers, groups, items);
        var reviewed = new HashSet<UUID>();
        contexts.forEach(
                (payment, context) -> {
                    if (context.reviewed() != null) reviewed.add(payment);
                });
        if (!reviewed.isEmpty()) {
            items =
                    items.stream()
                            .map(item -> active(item, reviewed))
                            .filter(Objects::nonNull)
                            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        }
        items.addAll(rejectedImports(id));

        List<Progress> progress = new ArrayList<>();
        for (Control control : store.controls(id)) {
            String currency = control.currency();
            var balances = records.stream().filter(r -> currency.equals(r.currency())).toList();
            var conditions = items.stream().filter(i -> currency.equals(i.currency())).toList();
            progress.add(
                    new Progress(
                            control,
                            statuses(balances, Kind.payment),
                            statuses(balances, Kind.invoice),
                            counts(conditions)));
        }
        var counts = counts(items);
        return new Snapshot(
                1,
                id,
                asOf,
                workspace.revision(),
                store.jdbc.queryForObject(
                        "SELECT count(*) FROM workspace_import WHERE workspace_id = ?",
                        Long.class,
                        id),
                store.jdbc.queryForObject(
                        "SELECT (SELECT count(*) FROM workspace_review WHERE workspace_id = ?) + (SELECT count(*) FROM workspace_payment_review WHERE workspace_id = ?)",
                        Long.class,
                        id,
                        id),
                run == null ? null : run.id(),
                run == null ? null : run.endingRevision(),
                coverage(run, workspace.revision(), evidence.values()),
                window,
                records.isEmpty()
                        ? "EMPTY"
                        : limited || counts.unassessed() > 0 ? "LIMITED" : "ASSESSED",
                progress,
                counts,
                items,
                run == null
                        ? !records.isEmpty()
                        : store.jdbc.queryForObject(
                                """
SELECT EXISTS (SELECT 1 FROM workspace_import
WHERE workspace_id=? AND created_at>? AND (result->>'accepted')::integer>0)
""",
                                Boolean.class,
                                id,
                                java.sql.Timestamp.from(run.createdAt())),
                run == null ? null : run.autoReferences(),
                run == null
                        ? List.of()
                        : store.jdbc.query(
                                """
SELECT a.currency, sum(a.amount_minor) AS amount
FROM workspace_match_settlement m
JOIN workspace_allocation a ON a.workspace_id=m.workspace_id AND a.settlement_id=m.settlement_id
WHERE m.workspace_id=? AND m.run_id=? GROUP BY a.currency ORDER BY a.currency
""",
                                (row, index) ->
                                        new AutomaticAmount(
                                                row.getString("currency"), row.getString("amount")),
                                id,
                                run.id()),
                contexts,
                !limited
                        && items.isEmpty()
                        && progress.stream().allMatch(p -> p.control().valid())
                        && progress.stream().anyMatch(p -> !p.control().paymentTotal().equals("0"))
                        && records.stream()
                                .filter(r -> r.kind() == Kind.payment && r.available() > 0)
                                .allMatch(r -> reviewed.contains(r.id()))
                        && !coverage(run, workspace.revision(), evidence.values())
                                .equals("LIMITED"));
    }

    private static Item active(Item item, Set<UUID> reviewed) {
        var related = item.related().stream().filter(r -> !reviewed.contains(r.id())).toList();
        if (related.size() == item.related().size()) return item;
        if (related.stream().noneMatch(r -> r.kind() == Kind.payment)) return null;
        var proposals =
                item.proposals().stream()
                        .filter(
                                p ->
                                        p.lines().stream()
                                                .noneMatch(l -> reviewed.contains(l.paymentId())))
                        .toList();
        String category =
                proposals.isEmpty()
                        ? "NO_CANDIDATES"
                        : proposals.size() == 1 ? "REVIEW_CANDIDATE" : "AMBIGUOUS_GROUP";
        return new Item(
                related.getFirst().id(),
                category,
                "Some payments in this group were left unapplied. Check the remaining options against your records.",
                item.status(),
                item.currency(),
                related,
                proposals,
                item.sourceExceptionId(),
                item.runId(),
                item.reviewState());
    }

    private static String coverage(MatchRun run, long revision, Collection<ExceptionCase> cases) {
        if (run == null) return "NO_RUN";
        if (run.endingRevision() != revision) return "STALE";
        return run.snapshot().recordLimitReached()
                        || cases.stream().anyMatch(item -> item.category().equals("SEARCH_LIMIT"))
                ? "LIMITED"
                : "CURRENT";
    }

    private static Map<String, Long> statuses(List<Balance> records, Kind kind) {
        Map<String, Long> counts = new TreeMap<>();
        for (Balance record : records) {
            if (record.kind() == kind) counts.merge(record.status(), 1L, Long::sum);
        }
        return counts;
    }

    private static Counts counts(List<Item> items) {
        Map<String, Long> categories = new TreeMap<>();
        int blocked = 0;
        int unassessed = 0;
        for (Item item : items) {
            categories.merge(item.category(), 1L, Long::sum);
            if (item.status().equals("BLOCKED")) blocked++;
            if (item.status().equals("UNASSESSED")) unassessed++;
        }
        return new Counts(
                items.size(), items.size() - blocked - unassessed, blocked, unassessed, categories);
    }

    private static Item condition(
            WorkspaceMatcher.ExceptionCase group, Map<UUID, ExceptionCase> evidence) {
        var records = group.records();
        var first = records.getFirst();
        // The same payment can occur in successive runs. Only one identifiable source
        // case may be cited, and a citation alone never authorizes a review.
        var original = evidence.get(first.id());
        var source =
                original != null
                                && records.stream()
                                        .filter(r -> r.kind() == Kind.payment)
                                        .allMatch(r -> evidence.get(r.id()) == original)
                        ? original
                        : null;
        var alternatives =
                group.proposals().stream()
                        .map(p -> new Proposal(null, p.evidence(), p.lines(), null))
                        .toList();
        boolean corresponding =
                source != null
                        && source.category().equals(group.category())
                        && source.related().equals(records)
                        && source.proposals().stream()
                                .map(Proposal::lines)
                                .toList()
                                .equals(alternatives.stream().map(Proposal::lines).toList());
        boolean reviewable = corresponding && source.reviewState().equals("OPEN");
        var proposals = alternatives;
        String message = group.message();
        if (reviewable) {
            proposals = source.proposals();
        } else if (corresponding) {
            proposals = List.of();
            message =
                    "The saved review is closed. Check the current balance and remittance before allocating manually. "
                            + (group.proposals().isEmpty() ? group.message() : "");
        }
        String status =
                switch (group.category()) {
                    case "SEARCH_LIMIT", "UNASSESSED" -> "UNASSESSED";
                    case "MISSING_EVIDENCE",
                            "REFERENCE_CONTRADICTION",
                            "REFERENCE_UNRESOLVED",
                            "REFERENCE_UNAVAILABLE",
                            "REFERENCE_SPLIT_UNCERTAIN" ->
                            "BLOCKED";
                    default -> "ACTIONABLE";
                };
        return new Item(
                first.id(),
                group.category(),
                message,
                status,
                first.currency(),
                records,
                proposals,
                source == null ? null : source.id(),
                source == null ? null : source.runId(),
                reviewable ? "OPEN" : "CURRENT");
    }

    private Map<UUID, Set<UUID>> appliedInvoices(UUID id) {
        Map<UUID, Set<UUID>> applied = new HashMap<>();
        store.jdbc.query(
                "SELECT payment_id, invoice_id FROM workspace_active_allocation WHERE workspace_id = ?",
                (ResultSet row) -> {
                    applied.computeIfAbsent(
                                    FinanceStore.uuid(row, "payment_id"), unused -> new HashSet<>())
                            .add(FinanceStore.uuid(row, "invoice_id"));
                },
                id);
        return applied;
    }

    private List<Item> rejectedImports(UUID id) {
        return store.jdbc.query(
                """
                SELECT id, filename, EXISTS (SELECT 1 FROM jsonb_array_elements(result->'issues') issue
                  WHERE issue->>'code' = 'SOURCE_CONFLICT') AS conflict
                FROM workspace_import WHERE workspace_id = ? AND result->>'valid' = 'false'
                ORDER BY created_at DESC, id
                """,
                (row, position) ->
                        new Item(
                                FinanceStore.uuid(row, "id"),
                                row.getBoolean("conflict") ? "IMPORT_CONFLICT" : "IMPORT_REJECTED",
                                "Check the rejected file "
                                        + row.getString("filename")
                                        + " in Imports. No records from this batch were added.",
                                "BLOCKED",
                                null,
                                List.of(),
                                List.of(),
                                null,
                                null,
                                "CURRENT"),
                id);
    }
}
