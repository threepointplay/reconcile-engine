package io.reconcile.workspace.review;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.Decision;
import io.reconcile.workspace.api.ApiModels.ReviewAction;
import io.reconcile.workspace.api.ApiModels.ReviewCommand;
import io.reconcile.workspace.api.ApiModels.ReviewState;
import io.reconcile.workspace.persistence.AuditLog;
import io.reconcile.workspace.persistence.DatabaseJson;
import io.reconcile.workspace.persistence.Fingerprints;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Applies human commands and writes decision, allocation, and audit records together. */
@Service
public class ReviewService {

    private static final String READ_DECISION =
            """
            SELECT d.*, f.id AS resolution_id
            FROM review_decision d
            LEFT JOIN financial_resolution f ON f.run_id = d.run_id AND f.decision_id = d.id
            WHERE d.run_id = :run AND d.exception_id = :exception
            """;

    private final JdbcClient jdbc;
    private final DatabaseJson json;
    private final AuditLog audit;

    public ReviewService(JdbcClient jdbc, DatabaseJson json, AuditLog audit) {
        this.jdbc = jdbc;
        this.json = json;
        this.audit = audit;
    }

    /**
     * The exception row serializes edits to one review. A separate unique invoice claim resolves
     * races between payments that share an eligible candidate. A lost claim rolls back the
     * decision.
     */
    @Transactional
    public Decision decide(UUID runId, UUID id, ReviewCommand command) {
        validateCommand(command);
        String actor = command.actor().strip();
        String reason = command.reason().strip();
        String fingerprint =
                Fingerprints.sha256(
                        json.write(
                                new ReviewCommand(
                                        command.requestId(),
                                        command.action(),
                                        command.expectedVersion(),
                                        actor,
                                        reason,
                                        command.invoiceSourceRow())));

        var current =
                jdbc.sql(
                                """
                SELECT review_state, version, kind, source_row FROM exception_record
                WHERE run_id = :run AND id = :exception FOR UPDATE
                """)
                        .param("run", runId)
                        .param("exception", id)
                        .query(
                                (row, index) ->
                                        new Current(
                                                ReviewState.valueOf(row.getString(1)),
                                                row.getInt(2),
                                                row.getString(3),
                                                row.getLong(4)))
                        .optional()
                        .orElseThrow(() -> ApiException.missing("Exception"));

        var previous =
                jdbc.sql(READ_DECISION + " AND d.request_key = :key")
                        .param("run", runId)
                        .param("exception", id)
                        .param("key", command.requestId())
                        .query(
                                (row, index) ->
                                        new Replay(
                                                row.getString("request_sha256"),
                                                ExceptionQueries.decision(row, index)))
                        .optional();
        if (previous.isPresent()) {
            if (fingerprint.equals(previous.get().sha256())) {
                return previous.get().decision();
            }
            throw ApiException.conflict(
                    "REVIEW_KEY_REUSED", "This request ID belongs to a different review decision.");
        }

        if (current.version() != command.expectedVersion()) {
            throw ApiException.conflict(
                    "STALE_REVIEW",
                    "This exception changed. Refresh and review the latest evidence.");
        }
        boolean allocated = hasAllocation(runId, id, current);
        ReviewState next = transition(current.state(), command.action(), allocated);
        Long invoiceRow = command.invoiceSourceRow();
        Candidate candidate = invoiceRow == null ? null : candidate(runId, id, invoiceRow);

        UUID decisionId = UUID.randomUUID();
        int nextVersion = current.version() + 1;
        jdbc.sql(
                        """
                INSERT INTO review_decision (
                    id, run_id, exception_id, request_key, request_sha256, actor, action, reason,
                    invoice_source_row, previous_state, resulting_state, resulting_version
                )
                VALUES (:id, :run, :exception, :key, :fingerprint, :actor, :action, :reason,
                        :invoice, :previous, :next, :version)
                """)
                .param("id", decisionId)
                .param("run", runId)
                .param("exception", id)
                .param("key", command.requestId())
                .param("fingerprint", fingerprint)
                .param("actor", actor)
                .param("action", command.action().name())
                .param("reason", reason)
                .param("invoice", invoiceRow)
                .param("previous", current.state().name())
                .param("next", next.name())
                .param("version", nextVersion)
                .update();

        UUID resolutionId =
                command.action() == ReviewAction.APPLY_EXACT_MATCH
                        ? allocate(runId, id, decisionId, candidate)
                        : null;
        jdbc.sql(
                        """
                UPDATE exception_record SET review_state = :state, version = :version
                WHERE run_id = :run AND id = :exception
                """)
                .param("state", next.name())
                .param("version", nextVersion)
                .param("run", runId)
                .param("exception", id)
                .update();

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("decisionId", decisionId);
        details.put("action", command.action());
        details.put("reason", reason);
        details.put("previousState", current.state());
        details.put("resultingState", next);
        details.put("previousVersion", current.version());
        details.put("version", nextVersion);
        if (candidate != null) {
            details.put("invoiceSourceRow", candidate.invoiceRow());
        }
        if (resolutionId != null) {
            details.put("currency", candidate.currency());
            details.put("amountMinor", Long.toString(candidate.amount()));
        }
        audit.append(runId, id, resolutionId, actor, "REVIEW_RECORDED", details);

        return jdbc.sql(READ_DECISION + " AND d.id = :decision")
                .param("run", runId)
                .param("exception", id)
                .param("decision", decisionId)
                .query(ExceptionQueries::decision)
                .single();
    }

    static void validateCommand(ReviewCommand command) {
        boolean candidateRequired =
                switch (command.action()) {
                    case CONFIRM_ASSOCIATION, REJECT_CANDIDATE, APPLY_EXACT_MATCH -> true;
                    default -> false;
                };
        if (candidateRequired != (command.invoiceSourceRow() != null)) {
            throw ApiException.invalid(
                    "INVALID_REVIEW_EVIDENCE", "Choose a candidate only for a candidate decision.");
        }
        if (command.actor().strip().isEmpty()
                || command.reason().strip().isEmpty()
                || command.actor().chars().anyMatch(Character::isISOControl)
                || command.reason().indexOf(0) >= 0) {
            throw ApiException.invalid("INVALID_REVIEW", "Enter a valid actor and reason.");
        }
    }

    static ReviewState transition(ReviewState state, ReviewAction action, boolean allocated) {
        if (action == ReviewAction.NOTE) {
            return state;
        }
        if (allocated) {
            throw ApiException.conflict(
                    "ALLOCATION_EXISTS", "An allocation is committed. You can add a note.");
        }
        if (action == ReviewAction.REOPEN) {
            if (state == ReviewState.OPEN) {
                throw ApiException.conflict(
                        "INVALID_TRANSITION", "This exception is already open.");
            }
            return ReviewState.OPEN;
        }
        if (state == ReviewState.REVIEWED) {
            throw ApiException.conflict(
                    "INVALID_TRANSITION", "Reopen this exception before making another decision.");
        }
        return switch (action) {
            case CONFIRM_ASSOCIATION, REJECT_CANDIDATE, APPLY_EXACT_MATCH -> ReviewState.REVIEWED;
            case DEFER -> ReviewState.DEFERRED;
            case REQUEST_EVIDENCE -> ReviewState.NEEDS_EVIDENCE;
            default -> throw new IllegalStateException("Unexpected review action: " + action);
        };
    }

    private boolean hasAllocation(UUID runId, UUID id, Current current) {
        return jdbc.sql(
                        """
                SELECT EXISTS (
                    SELECT 1 FROM financial_resolution WHERE run_id = :run
                      AND (exception_id = :exception OR (:invoice AND invoice_source_row = :line))
                )
                """)
                .param("run", runId)
                .param("exception", id)
                .param("invoice", current.kind().equals("invoice"))
                .param("line", current.sourceRow())
                .query(Boolean.class)
                .single();
    }

    private Candidate candidate(UUID runId, UUID id, long invoiceRow) {
        return jdbc.sql(
                        """
                SELECT invoice_source_row, currency, amount_minor
                FROM candidate_evidence
                WHERE run_id = :run AND exception_id = :exception AND invoice_source_row = :invoice
                """)
                .param("run", runId)
                .param("exception", id)
                .param("invoice", invoiceRow)
                .query(
                        (row, index) ->
                                new Candidate(row.getLong(1), row.getString(2), row.getLong(3)))
                .optional()
                .orElseThrow(
                        () ->
                                ApiException.invalid(
                                        "INELIGIBLE_CANDIDATE",
                                        "The selected invoice is outside this exception's deterministic candidate set."));
    }

    private UUID allocate(UUID runId, UUID id, UUID decisionId, Candidate candidate) {
        // Serialize a settlement against any review of the affected invoice exception.
        jdbc.sql(
                        """
                SELECT id FROM exception_record
                WHERE run_id = :run AND kind = 'invoice' AND source_row = :invoice
                FOR UPDATE
                """)
                .param("run", runId)
                .param("invoice", candidate.invoiceRow())
                .query(UUID.class)
                .optional()
                .orElseThrow(
                        () ->
                                ApiException.conflict(
                                        "ALLOCATION_CONFLICT",
                                        "The original invoice exception is unavailable."));
        // The composite FK pins the amount and currency to the immutable eligibility evidence.
        // The unique keys revalidate available payment and invoice balances at commitment.
        UUID resolutionId = UUID.randomUUID();
        int inserted =
                jdbc.sql(
                                """
                INSERT INTO financial_resolution
                    (id, run_id, exception_id, decision_id, invoice_source_row, currency, amount_minor)
                VALUES (:id, :run, :exception, :decision, :invoice, :currency, :amount)
                ON CONFLICT DO NOTHING
                """)
                        .param("id", resolutionId)
                        .param("run", runId)
                        .param("exception", id)
                        .param("decision", decisionId)
                        .param("invoice", candidate.invoiceRow())
                        .param("currency", candidate.currency())
                        .param("amount", candidate.amount())
                        .update();
        if (inserted == 0) {
            throw ApiException.conflict(
                    "ALLOCATION_CONFLICT",
                    "The selected invoice or payment has already been allocated.");
        }
        return resolutionId;
    }

    private record Current(ReviewState state, int version, String kind, long sourceRow) {}

    private record Replay(String sha256, Decision decision) {}

    private record Candidate(long invoiceRow, String currency, long amount) {}
}
