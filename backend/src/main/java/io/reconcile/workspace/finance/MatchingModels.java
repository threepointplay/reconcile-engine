package io.reconcile.workspace.finance;

import io.reconcile.workspace.finance.FinanceModels.AllocationLine;
import io.reconcile.workspace.finance.FinanceModels.Balance;
import io.reconcile.workspace.finance.FinanceModels.Control;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class MatchingModels {
    private MatchingModels() {}

    public record RunCommand(UUID requestId, Integer windowDays, boolean autoReferences) {}

    public record Snapshot(
            int evaluatedRecords,
            int automaticGroups,
            int automaticAllocations,
            int exceptions,
            boolean recordLimitReached,
            List<Control> controls) {}

    public record MatchRun(
            UUID id,
            Instant createdAt,
            int windowDays,
            boolean autoReferences,
            long startingRevision,
            long endingRevision,
            Snapshot snapshot) {}

    public record Proposal(UUID id, String evidence, List<AllocationLine> lines, String decision) {}

    public record ExceptionCase(
            UUID id,
            UUID runId,
            String category,
            String message,
            String reviewState,
            List<Balance> related,
            List<Proposal> proposals) {}

    public enum Action {
        CONFIRM,
        REJECT,
        DISMISS
    }

    public record ReviewCommand(
            UUID requestId,
            UUID proposalId,
            Action action,
            Long expectedRevision,
            String actor,
            String reason,
            Long paymentReviewVersion) {}

    public record Decision(
            UUID id,
            UUID exceptionId,
            UUID proposalId,
            UUID settlementId,
            Action action,
            String actor,
            String reason,
            String resultingState,
            Instant createdAt) {}
}
