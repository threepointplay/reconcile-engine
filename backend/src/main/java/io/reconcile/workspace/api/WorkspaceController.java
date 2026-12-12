package io.reconcile.workspace.api;

import io.reconcile.workspace.api.ApiModels.AuditEvent;
import io.reconcile.workspace.api.ApiModels.Decision;
import io.reconcile.workspace.api.ApiModels.ExceptionDetail;
import io.reconcile.workspace.api.ApiModels.ExceptionItem;
import io.reconcile.workspace.api.ApiModels.JobStatus;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.api.ApiModels.RecordKind;
import io.reconcile.workspace.api.ApiModels.ReviewCommand;
import io.reconcile.workspace.api.ApiModels.ReviewState;
import io.reconcile.workspace.api.ApiModels.Run;
import io.reconcile.workspace.api.ApiModels.RunDetail;
import io.reconcile.workspace.api.ApiModels.Summary;
import io.reconcile.workspace.review.ExceptionQueries;
import io.reconcile.workspace.review.ReviewService;
import io.reconcile.workspace.runs.RunQueries;
import io.reconcile.workspace.runs.RunSubmission;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Public local-workspace API. Financial operations run in transactional application services. */
@RestController
@RequestMapping("/api/v1")
class WorkspaceController {

    private final RunSubmission submission;
    private final RunQueries runs;
    private final ExceptionQueries exceptions;
    private final ReviewService review;

    WorkspaceController(
            RunSubmission submission,
            RunQueries runs,
            ExceptionQueries exceptions,
            ReviewService review) {
        this.submission = submission;
        this.runs = runs;
        this.exceptions = exceptions;
        this.review = review;
    }

    @PostMapping(value = "/runs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<Run> submit(
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestPart MultipartFile invoices,
            @RequestPart MultipartFile payments,
            @RequestParam(defaultValue = "7") @Min(0) @Max(3652058) int reviewWindowDays,
            @RequestParam(defaultValue = "false") boolean aiEnabled) {
        UUID id = submission.submit(key, invoices, payments, reviewWindowDays, aiEnabled);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/runs/" + id))
                .body(runs.required(id));
    }

    @GetMapping("/runs")
    PageResult<Run> runs(
            @RequestParam(required = false) JobStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return runs.list(status, page, size);
    }

    @GetMapping("/jobs/{jobId}")
    Run job(@PathVariable UUID jobId) {
        return runs.job(jobId);
    }

    @GetMapping("/runs/{runId}")
    RunDetail detail(@PathVariable UUID runId) {
        return runs.detail(runId);
    }

    @GetMapping("/runs/{runId}/summary")
    Summary summary(@PathVariable UUID runId) {
        return runs.summary(runId);
    }

    @GetMapping("/runs/{runId}/exceptions")
    PageResult<ExceptionItem> exceptions(
            @PathVariable UUID runId,
            @RequestParam(defaultValue = "") @Size(max = 120) String search,
            @RequestParam(required = false) @Size(max = 80) String category,
            @RequestParam(required = false) ReviewState state,
            @RequestParam(required = false) RecordKind kind,
            @RequestParam(required = false) Boolean allocated,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        return exceptions.list(runId, search, category, state, kind, allocated, page, size);
    }

    @GetMapping("/runs/{runId}/exceptions/{id}")
    ExceptionDetail exception(@PathVariable UUID runId, @PathVariable UUID id) {
        return exceptions.detail(runId, id);
    }

    @GetMapping("/runs/{runId}/exceptions/{id}/decisions")
    PageResult<Decision> decisions(
            @PathVariable UUID runId,
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return exceptions.decisions(runId, id, page, size);
    }

    @PostMapping("/runs/{runId}/exceptions/{id}/decisions")
    Decision review(
            @PathVariable UUID runId,
            @PathVariable UUID id,
            @Valid @RequestBody ReviewCommand command) {
        return review.decide(runId, id, command);
    }

    @GetMapping("/runs/{runId}/audit")
    PageResult<AuditEvent> audit(
            @PathVariable UUID runId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "30") @Min(1) @Max(100) int size) {
        return runs.audit(runId, page, size);
    }

    @GetMapping("/runs/{runId}/artifacts/{filename}")
    ResponseEntity<byte[]> report(@PathVariable UUID runId, @PathVariable String filename) {
        var export = runs.export(runId, filename);
        return attachment(export.filename(), export.sha256(), export.content());
    }

    @GetMapping("/runs/{runId}/inputs/{kind}")
    ResponseEntity<byte[]> input(@PathVariable UUID runId, @PathVariable RecordKind kind) {
        var input = runs.input(runId, kind);
        return attachment(input.filename(), input.sha256(), input.content());
    }

    private ResponseEntity<byte[]> attachment(String filename, String digest, byte[] bytes) {
        String disposition =
                ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.UTF_8)
                        .build()
                        .toString();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header("X-Content-Type-Options", "nosniff")
                .eTag(digest)
                .body(bytes);
    }
}
