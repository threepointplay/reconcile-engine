package io.reconcile.workspace.finance;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class FinanceModels {
    private FinanceModels() {}

    public enum Kind {
        invoice,
        payment
    }

    public record Workspace(UUID id, String name, long revision, Instant createdAt) {}

    public record CreateWorkspace(UUID requestId, String name) {}

    public record Control(
            String currency,
            String invoiceTotal,
            String outstanding,
            String paymentTotal,
            String unapplied,
            String allocated,
            boolean valid) {}

    public record Balance(
            UUID id,
            Kind kind,
            String sourceNamespace,
            String sourceId,
            String customer,
            String reference,
            LocalDate date,
            String currency,
            String totalMinor,
            String remainingMinor,
            String status,
            UUID importId,
            int sourceRecord) {
        String appliedMinor() {
            return Long.toString(Long.parseLong(totalMinor) - available());
        }

        long available() {
            return Long.parseLong(remainingMinor);
        }
    }

    public record ImportIssue(int record, String code, String message) {}

    public record ImportPreview(
            List<String> headers,
            Map<String, String> mapping,
            List<Map<String, String>> sample,
            List<ImportIssue> issues,
            int records,
            int accepted,
            int duplicates,
            boolean valid) {}

    public record ImportBatch(
            UUID id,
            Kind kind,
            String sourceNamespace,
            String filename,
            String sha256,
            Instant createdAt,
            ImportPreview result) {}

    public record AllocationLine(UUID paymentId, UUID invoiceId, String amountMinor) {}

    public record AllocationCommand(
            UUID requestId,
            Long expectedRevision,
            String actor,
            String reason,
            List<AllocationLine> lines,
            UUID sourceExceptionId,
            Long paymentReviewVersion) {
        public AllocationCommand(
                UUID requestId,
                Long expectedRevision,
                String actor,
                String reason,
                List<AllocationLine> lines,
                UUID sourceExceptionId) {
            this(requestId, expectedRevision, actor, reason, lines, sourceExceptionId, null);
        }

        public AllocationCommand(
                UUID requestId,
                Long expectedRevision,
                String actor,
                String reason,
                List<AllocationLine> lines) {
            this(requestId, expectedRevision, actor, reason, lines, null);
        }
    }

    public record ReversalCommand(
            UUID requestId, String actor, String reason, Long expectedRevision) {
        public ReversalCommand(UUID requestId, String actor, String reason) {
            this(requestId, actor, reason, null);
        }
    }

    public record BalanceChange(
            UUID id,
            Kind kind,
            String sourceId,
            String currency,
            String beforeMinor,
            String afterMinor) {}

    public record AllocationPreview(
            long revision, List<BalanceChange> balances, long paymentReviewVersion) {}

    public record PostedLine(
            UUID paymentId,
            UUID invoiceId,
            String amountMinor,
            String currency,
            String paymentSourceId,
            String invoiceSourceId) {}

    public record Settlement(
            UUID id,
            String type,
            String actor,
            String reason,
            UUID reversesId,
            UUID reversedBy,
            Instant createdAt,
            List<PostedLine> lines,
            UUID sourceExceptionId) {}

    public record RecordDetail(
            Balance balance, io.reconcile.workspace.api.ApiModels.PageResult<Settlement> history) {}
}
