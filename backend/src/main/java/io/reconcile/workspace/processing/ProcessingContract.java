package io.reconcile.workspace.processing;

import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Versioned private HTTP messages. The processor receives bytes and stable logical identifiers. */
public final class ProcessingContract {

    public static final int VERSION = 1;
    public static final int MAX_RESULT_BYTES = 64 * 1024 * 1024;

    private ProcessingContract() {}

    public record Input(String sha256, byte[] content) {}

    public record Request(
            int version,
            UUID runId,
            UUID jobId,
            int reviewWindowDays,
            boolean aiEnabled,
            Input invoices,
            Input payments) {}

    public record Result(
            int version,
            UUID runId,
            UUID jobId,
            String invoiceSha256,
            String paymentSha256,
            int reviewWindowDays,
            Boolean aiEnabled,
            List<JsonNode> summary,
            List<JsonNode> controlTotals,
            List<JsonNode> matches,
            List<JsonNode> invoiceStatus,
            List<JsonNode> exceptions,
            List<JsonNode> candidates,
            List<JsonNode> advisory,
            List<Artifact> artifacts) {}

    public record Artifact(String name, String sha256, byte[] content) {}

    public record Received(Result result, String sha256) {}

    public record Failure(String code, String message, boolean retryable) {}
}
