package io.reconcile.workspace.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Public workflow contracts. Money is serialized as decimal strings of integer minor units. */
public final class ApiModels {

    private ApiModels() {}

    public enum JobStatus {
        QUEUED,
        RUNNING,
        COMPLETED,
        FAILED
    }

    public enum RecordKind {
        invoice,
        payment
    }

    public enum ReviewState {
        OPEN,
        REVIEWED,
        DEFERRED,
        NEEDS_EVIDENCE
    }

    public enum ReviewAction {
        CONFIRM_ASSOCIATION,
        REJECT_CANDIDATE,
        DEFER,
        REQUEST_EVIDENCE,
        REOPEN,
        NOTE,
        APPLY_EXACT_MATCH
    }

    public record PageResult<T>(List<T> items, int page, int size, long total) {}

    public record Dataset(RecordKind kind, String filename, String sha256, int bytes) {}

    public record Run(
            UUID id,
            UUID jobId,
            JobStatus status,
            int attempt,
            Instant createdAt,
            Instant finishedAt,
            int reviewWindowDays,
            boolean aiEnabled,
            String errorCode,
            String errorMessage) {}

    public record RunDetail(
            Run run,
            List<Dataset> inputs,
            List<Artifact> artifacts,
            long exceptionCount,
            Integer resultVersion,
            String resultSha256) {}

    public record Artifact(String filename, String sha256, int bytes) {}

    public record Control(
            RecordKind kind,
            String currency,
            String rawMinor,
            String acceptedMinor,
            String invalidMinor,
            String duplicateMinor,
            String originalConfirmedMinor,
            String originalUnresolvedMinor,
            String resolutionMinor,
            String confirmedMinor,
            String unresolvedMinor,
            long rawRecords,
            long rawUnquantifiedRecords,
            long acceptedRecords,
            long invalidRecords,
            long duplicateRecords) {}

    public record Summary(
            Map<String, Long> metrics,
            List<Control> controls,
            Map<String, Long> exceptionCategories,
            long financialResolutions) {}

    public record ExceptionItem(
            UUID id,
            RecordKind kind,
            long sourceRow,
            String recordId,
            String category,
            String explanation,
            String currency,
            String amountMinor,
            ReviewState reviewState,
            int version,
            boolean allocated) {}

    public record Candidate(
            long invoiceSourceRow,
            String invoiceId,
            String currency,
            String amountMinor,
            int dateDistanceDays,
            long candidateCount,
            boolean available,
            JsonNode invoice) {}

    public record Advisory(
            String status,
            String reason,
            Integer rank,
            Long invoiceSourceRow,
            JsonNode evidence,
            String discrepancies,
            String model,
            String promptVersion) {}

    public record ExceptionDetail(
            ExceptionItem item,
            JsonNode original,
            List<Candidate> candidates,
            List<Advisory> advisory,
            Resolution resolution) {}

    public record ReviewCommand(
            @NotNull UUID requestId,
            @NotNull ReviewAction action,
            @NotNull @Min(0) Integer expectedVersion,
            @NotBlank @Size(max = 120) String actor,
            @NotBlank @Size(max = 2000) String reason,
            @Min(2) Long invoiceSourceRow) {}

    public record Decision(
            UUID id,
            UUID exceptionId,
            String actor,
            Instant occurredAt,
            ReviewAction action,
            String reason,
            Long invoiceSourceRow,
            ReviewState previousState,
            ReviewState resultingState,
            int version,
            UUID resolutionId) {}

    public record Resolution(
            UUID id, UUID decisionId, long invoiceSourceRow, String currency, String amountMinor) {}

    public record AuditEvent(
            long id,
            UUID exceptionId,
            UUID resolutionId,
            Instant occurredAt,
            String actor,
            String type,
            @Schema(type = "object") JsonNode details) {}
}
