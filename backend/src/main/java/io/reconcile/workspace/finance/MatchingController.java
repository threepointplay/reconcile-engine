package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.PageResult;
import io.reconcile.workspace.finance.MatchingModels.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v4/workspaces/{workspace}")
class MatchingController {
    private final PaymentReviews payments;
    private final CurrentWork current;
    private final FinanceStore store;
    private final WorkspaceMatching matching;
    private final WorkspaceExports exports;
    private final ProposalAdvice advice;

    MatchingController(
            CurrentWork current,
            PaymentReviews payments,
            FinanceStore store,
            WorkspaceMatching matching,
            WorkspaceExports exports,
            ProposalAdvice advice) {
        this.current = current;
        this.payments = payments;
        this.store = store;
        this.matching = matching;
        this.exports = exports;
        this.advice = advice;
    }

    @GetMapping("/current-work")
    ResponseEntity<CurrentWork.Snapshot> currentWork(
            @PathVariable UUID workspace, @RequestParam(defaultValue = "false") boolean download) {
        var response =
                ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore());
        if (download) {
            response.header(
                    HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment()
                            .filename("current-work-v1-" + workspace + ".json")
                            .build()
                            .toString());
        }
        return response.body(current.read(workspace));
    }

    @PostMapping("/payments/{payment}/reviews")
    PaymentReviews.Decision decide(
            @PathVariable UUID workspace,
            @PathVariable UUID payment,
            @RequestBody PaymentReviews.Command command) {
        return current.decide(workspace, payment, command);
    }

    @GetMapping("/payment-reviews")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<PaymentReviews.Decision> history(
            @PathVariable UUID workspace,
            @RequestParam(required = false) UUID payment,
            @RequestParam(defaultValue = "0") @Min(0) int page) {
        store.workspace(workspace, false);
        return payments.history(workspace, payment, page, 25);
    }

    @PostMapping("/runs")
    MatchRun run(@PathVariable UUID workspace, @RequestBody RunCommand command) {
        return matching.run(workspace, command);
    }

    @GetMapping("/runs")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<MatchRun> runs(
            @PathVariable UUID workspace,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        store.workspace(workspace, false);
        return matching.runs(workspace, page, size);
    }

    @GetMapping("/runs/{run}")
    MatchRun run(@PathVariable UUID workspace, @PathVariable UUID run) {
        return matching.getRun(workspace, run);
    }

    @GetMapping("/runs/{run}/exceptions")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<ExceptionCase> exceptions(
            @PathVariable UUID workspace,
            @PathVariable UUID run,
            @RequestParam(defaultValue = "") @Size(max = 256) String search,
            @RequestParam(defaultValue = "") String state,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        if (!Set.of("", "OPEN", "CONFIRMED", "REJECTED", "DISMISSED").contains(state)) {
            throw ApiException.invalid("INVALID_REVIEW_STATE", "Choose a supported review status.");
        }
        return matching.exceptions(workspace, run, state, search, page, size);
    }

    @GetMapping("/exceptions/{exception}")
    ExceptionCase exception(@PathVariable UUID workspace, @PathVariable UUID exception) {
        return matching.getException(workspace, exception);
    }

    @PostMapping("/exceptions/{exception}/reviews")
    Decision review(
            @PathVariable UUID workspace,
            @PathVariable UUID exception,
            @RequestBody ReviewCommand command) {
        return matching.review(workspace, exception, command);
    }

    @GetMapping("/advice-mode")
    ResponseEntity<ProposalAdvice.Mode> mode(@PathVariable UUID workspace) {
        store.workspace(workspace, false);
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .body(advice.mode());
    }

    @PostMapping("/exceptions/{exception}/advice")
    ProposalAdvice.Advice advice(
            @PathVariable UUID workspace,
            @PathVariable UUID exception,
            @RequestHeader(value = "X-Clerklet-Advice-Mode", defaultValue = "") @Size(max = 8)
                    String mode) {
        return advice.suggest(workspace, exception, mode);
    }

    @GetMapping("/reviews")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    PageResult<Decision> reviews(
            @PathVariable UUID workspace,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        store.workspace(workspace, false);
        return matching.decisions(workspace, page, size);
    }

    @GetMapping("/export")
    ResponseEntity<StreamingResponseBody> export(@PathVariable UUID workspace) {
        store.workspace(workspace, false);
        return download(
                "reconciliation-" + workspace + ".jsonl",
                output -> exports.workspace(workspace, output));
    }

    @GetMapping("/runs/{run}/report")
    ResponseEntity<StreamingResponseBody> report(
            @PathVariable UUID workspace, @PathVariable UUID run) {
        matching.getRun(workspace, run);
        return download(
                "reconciliation-run-" + run + ".jsonl",
                output -> exports.run(workspace, run, output));
    }

    private static ResponseEntity<StreamingResponseBody> download(
            String name, StreamingResponseBody body) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/x-ndjson"))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(body);
    }
}
