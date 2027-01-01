package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.finance.FinanceModels.Kind;
import io.reconcile.workspace.finance.MatchingModels.ExceptionCase;
import io.reconcile.workspace.finance.MatchingModels.Proposal;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.IntFunction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class WorkspaceExports {
    private static final int PAGE_SIZE = 100;
    private final PaymentReviews payments;
    private final FinanceStore store;
    private final WorkspaceMatching matching;

    WorkspaceExports(FinanceStore store, WorkspaceMatching matching, PaymentReviews payments) {
        this.payments = payments;
        this.store = store;
        this.matching = matching;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public void workspace(UUID workspace, OutputStream stream) throws IOException {
        var out = new BufferedOutputStream(stream);
        entry(out, "workspace", store.workspace(workspace, false));
        for (var control : store.controls(workspace)) entry(out, "control", control);
        for (Kind kind : Kind.values()) {
            entries(
                    out,
                    kind.name(),
                    page -> store.records(workspace, kind, "", "", page, PAGE_SIZE));
        }
        entries(out, "import", page -> store.imports(workspace, page, PAGE_SIZE));
        entries(out, "allocation", page -> store.settlements(workspace, null, page, PAGE_SIZE));
        entries(out, "run", page -> matching.runs(workspace, page, PAGE_SIZE));
        entries(out, "review", page -> matching.decisions(workspace, page, PAGE_SIZE));
        entries(out, "paymentReview", page -> payments.history(workspace, null, page, PAGE_SIZE));
        var recent = matching.runs(workspace, 0, 1).items();
        if (!recent.isEmpty()) {
            UUID run = recent.getFirst().id();
            entries(
                    out,
                    "exception",
                    page -> matching.exceptions(workspace, run, "", "", page, PAGE_SIZE));
        }
        out.flush();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public void run(UUID workspace, UUID run, OutputStream stream) throws IOException {
        var out = new BufferedOutputStream(stream);
        entry(out, "run", matching.getRun(workspace, run));
        entries(
                out,
                "exception",
                page -> {
                    var original = matching.exceptions(workspace, run, "", "", page, PAGE_SIZE);
                    var items =
                            original.items().stream()
                                    .map(
                                            item ->
                                                    new ExceptionCase(
                                                            item.id(),
                                                            item.runId(),
                                                            item.category(),
                                                            item.message(),
                                                            "OPEN",
                                                            item.related(),
                                                            item.proposals().stream()
                                                                    .map(
                                                                            proposal ->
                                                                                    new Proposal(
                                                                                            proposal
                                                                                                    .id(),
                                                                                            proposal
                                                                                                    .evidence(),
                                                                                            proposal
                                                                                                    .lines(),
                                                                                            null))
                                                                    .toList()))
                                    .toList();
                    return new PageResult<>(items, page, PAGE_SIZE, original.total());
                });
        for (UUID id :
                store.jdbc.query(
                        """
                SELECT settlement_id FROM workspace_match_settlement WHERE workspace_id = ? AND run_id = ? ORDER BY settlement_id
                """,
                        (row, position) -> FinanceStore.uuid(row, "settlement_id"),
                        workspace,
                        run)) {
            var settlement = store.settlement(workspace, id);
            // Keep the report's posted lines even when a later operation reverses them.
            entry(
                    out,
                    "posted",
                    new Posted(settlement.id(), settlement.createdAt(), settlement.lines()));
        }
        out.flush();
    }

    private <T> void entries(OutputStream out, String type, IntFunction<PageResult<T>> load)
            throws IOException {
        int page = 0;
        PageResult<T> batch;
        do {
            batch = load.apply(page++);
            for (T value : batch.items()) entry(out, type, value);
        } while ((long) page * PAGE_SIZE < batch.total());
    }

    private void entry(OutputStream out, String type, Object value) throws IOException {
        out.write(store.json.write(new Entry(type, value)).getBytes(StandardCharsets.UTF_8));
        out.write('\n');
    }

    private record Entry(String type, Object data) {}

    private record Posted(
            UUID id, java.time.Instant createdAt, java.util.List<FinanceModels.PostedLine> lines) {}
}
