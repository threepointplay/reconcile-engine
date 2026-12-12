package io.reconcile.workspace;

import static io.reconcile.workspace.api.ApiModels.RecordKind.payment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.api.ApiModels.Decision;
import io.reconcile.workspace.api.ApiModels.JobStatus;
import io.reconcile.workspace.api.ApiModels.ReviewAction;
import io.reconcile.workspace.api.ApiModels.ReviewCommand;
import io.reconcile.workspace.persistence.Fingerprints;
import io.reconcile.workspace.processing.JobQueue;
import io.reconcile.workspace.processing.JobQueue.Claim;
import io.reconcile.workspace.processing.ProcessingContract.Failure;
import io.reconcile.workspace.processing.ProcessingContract.Input;
import io.reconcile.workspace.processing.ProcessingContract.Received;
import io.reconcile.workspace.processing.ProcessingContract.Request;
import io.reconcile.workspace.processing.ProcessingContract.Result;
import io.reconcile.workspace.processing.ProcessingException;
import io.reconcile.workspace.processing.ProcessorClient;
import io.reconcile.workspace.processing.ResultPublisher;
import io.reconcile.workspace.processing.ResultValidator;
import io.reconcile.workspace.review.ExceptionQueries;
import io.reconcile.workspace.review.ReviewService;
import io.reconcile.workspace.runs.RunQueries;
import io.reconcile.workspace.runs.RunSubmission;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest(properties = "reconcile.worker-enabled=false")
@AutoConfigureMockMvc
@EnabledIf("hasDatabase")
class WorkspaceIntegrationTest {

    private static final String SCHEMA = "test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String INVOICES =
            """
            invoice_id,customer_id,invoice_date,amount,currency
            INV-1,C-1,2026-01-01,15.00,CAD
            """;
    private static final String PAYMENTS =
            """
            payment_id,invoice_reference,payment_date,amount,currency,customer_id
            PAY-1,,2026-01-02,15.00,CAD,C-1
            PAY-2,,2026-01-03,15.00,CAD,C-1
            """;
    private static PostgreSQLContainer container;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private RunSubmission submission;
    @Autowired private RunQueries runs;
    @Autowired private JobQueue jobs;
    @Autowired private ProcessorClient processor;
    @Autowired private ResultValidator validator;
    @Autowired private ResultPublisher publisher;
    @Autowired private ExceptionQueries exceptions;
    @Autowired private ReviewService review;
    @Autowired private ObjectMapper mapper;

    static boolean hasDatabase() {
        return System.getenv("RECONCILE_TEST_DB_URL") != null
                || "true".equals(System.getenv("RECONCILE_TEST_REQUIRE_POSTGRES"))
                || DockerClientFactory.instance().isDockerAvailable();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String external = System.getenv("RECONCILE_TEST_DB_URL");
        if (external == null) {
            container = new PostgreSQLContainer("postgres:17.9-alpine");
            container.start();
        }
        String url = external == null ? container.getJdbcUrl() : external;
        properties.add(
                "spring.datasource.url",
                () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA);
        properties.add("spring.flyway.schemas", () -> SCHEMA);
        properties.add(
                "spring.datasource.username",
                () ->
                        external == null
                                ? container.getUsername()
                                : System.getenv()
                                        .getOrDefault("RECONCILE_TEST_DB_USER", "reconcile"));
        properties.add(
                "spring.datasource.password",
                () ->
                        external == null
                                ? container.getPassword()
                                : System.getenv().getOrDefault("RECONCILE_TEST_DB_PASSWORD", ""));
        properties.add(
                "reconcile.processor-url",
                () ->
                        System.getenv()
                                .getOrDefault(
                                        "RECONCILE_TEST_PROCESSOR_URL", "http://127.0.0.1:8090"));
    }

    @BeforeEach
    void clearTestRows() {
        jdbc.execute("TRUNCATE reconciliation_run CASCADE");
    }

    @AfterAll
    static void stopContainer() {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    void sameSubmissionReplaysAndDifferentContentConflicts() throws Exception {
        UUID key = UUID.randomUUID();
        UUID run = submit(key);
        assertThat(submit(key)).isEqualTo(run);
        assertThatThrownBy(
                        () ->
                                submission.submit(
                                        key,
                                        source("invoices", INVOICES),
                                        source("payments", PAYMENTS + "\n"),
                                        7,
                                        false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("different inputs");

        mvc.perform(get("/api/v1/runs/{runId}", run))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.status").value("QUEUED"))
                .andExpect(jsonPath("$.inputs[0].filename").value("invoices.csv"));
        mvc.perform(get("/api/v1/runs/{runId}/summary", run))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RESULT_PENDING"));
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/runs'].post").exists());
        mvc.perform(multipart("/api/v1/runs").file(source("invoices", INVOICES)))
                .andExpect(status().isBadRequest());
        assertThat(runs.audit(run, 0, 10).items()).hasSize(1);
    }

    @Test
    void competingWorkersClaimOnceAndExpiredLeasesRecoverUntilTheLimit() throws Exception {
        UUID run = submit(UUID.randomUUID());
        var claims = race(jobs::claim, jobs::claim);
        assertThat(claims.stream().flatMap(Optional::stream).toList()).hasSize(1);
        Claim first = claims.stream().flatMap(Optional::stream).findFirst().orElseThrow();
        assertThat(first.runId()).isEqualTo(run);

        expire(first);
        Claim next = jobs.claim().orElseThrow();
        assertThat(next.token()).isNotEqualTo(first.token());
        assertThat(next.attempt()).isEqualTo(2);

        jobs.fail(first, new Failure("OLD_WORKER", "Stale attempt", false));
        assertThat(runs.required(run).status()).isEqualTo(JobStatus.RUNNING);
        expire(next);
        expire(jobs.claim().orElseThrow());
        assertThat(runs.required(run).status()).isEqualTo(JobStatus.FAILED);
        assertThat(runs.required(run).errorCode()).isEqualTo("LEASE_EXPIRED");
    }

    @Test
    void retriesTransientFailuresAndKeepsFailureAuditInTheSameTransaction() {
        UUID run = submit(UUID.randomUUID());
        Claim job = jobs.claim().orElseThrow();
        var failure = new Failure("PROCESSOR_UNAVAILABLE", "Processor offline", true);

        jobs.fail(job, failure);

        assertThat(runs.required(run).status()).isEqualTo(JobStatus.QUEUED);
        assertThat(jobs.claim()).isEmpty();
        assertThat(runs.audit(run, 0, 10).items().getFirst().details().path("code").textValue())
                .isEqualTo(failure.code());
    }

    @Test
    void privateProcessorPublishesVerifiedEvidenceAndMalformedInputsFailIndependently() {
        requireProcessor();
        UUID run = submit(UUID.randomUUID());
        Claim claim = jobs.claim().orElseThrow();
        var request = jobs.request(claim);
        var response = processor.process(request);
        var retry = processor.process(request);
        assertThat(retry.sha256()).isEqualTo(response.sha256());

        var result = validator.validate(request, response);
        assertThat(publisher.publish(claim, result)).isTrue();
        assertThat(publisher.publish(claim, result)).isFalse();
        assertThat(runs.detail(run).exceptionCount()).isEqualTo(3);
        assertThat(runs.detail(run).resultSha256()).isEqualTo(response.sha256());
        assertThat(
                        exceptions
                                .list(run, "PAY-2", "review_candidate", null, payment, null, 0, 5)
                                .items())
                .hasSize(1);
        var report = runs.export(run, "report.html");
        assertThat(Fingerprints.sha256(report.content())).isEqualTo(report.sha256());

        UUID invalid =
                submission.submit(
                        UUID.randomUUID(),
                        source("invoices", "wrong_header\n"),
                        source("payments", PAYMENTS),
                        7,
                        false);
        Claim invalidJob = jobs.claim().orElseThrow();
        assertThatThrownBy(() -> processor.process(jobs.request(invalidJob)))
                .isInstanceOfSatisfying(
                        ProcessingException.class,
                        error -> {
                            assertThat(error.failure().code()).isEqualTo("INVALID_INPUT");
                            jobs.fail(invalidJob, error.failure());
                        });
        assertThat(runs.required(invalid).status()).isEqualTo(JobStatus.FAILED);
        assertThat(runs.detail(invalid).artifacts()).isEmpty();
    }

    @Test
    void failedPublicationRollsBackAndAnExpiredAttemptCannotPublish() {
        requireProcessor();
        UUID run = submit(UUID.randomUUID());
        Claim first = jobs.claim().orElseThrow();
        var request = jobs.request(first);
        var received = processor.process(request);
        var invalid =
                validator.validate(request, new Received(received.result(), "invalid-digest"));

        assertThatThrownBy(() -> publisher.publish(first, invalid))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(runs.required(run).status()).isEqualTo(JobStatus.RUNNING);
        assertThat(runs.detail(run).artifacts()).isEmpty();

        var valid = validator.validate(request, received);
        expire(first);
        assertThat(publisher.publish(first, valid)).isFalse();
        assertThat(publisher.publish(jobs.claim().orElseThrow(), valid)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "customer",
                "date window",
                "date distance",
                "partial invoice",
                "invoice identity",
                "payment identity",
                "omitted explicit link"
            })
    void invalidCandidatesCannotPublishOrAuthorizeSettlement(String defect) {
        requireProcessor();
        String invoices =
                INVOICES
                        + """
                  INV-OTHER,C-2,2026-01-01,15.00,CAD
                  INV-LATE,C-1,2026-02-01,15.00,CAD
                  INV-PART,C-1,2026-01-01,20.00,CAD
                  """;
        String payments = PAYMENTS + "PAY-SPLIT,INV-PART,2026-01-04,5.00,CAD,C-1\n";
        String submitted =
                defect.equals("omitted explicit link")
                        ? payments + "PAY-LINK,INV-1,2026-01-04,1.00,CAD,C-1\n"
                        : payments;
        UUID run =
                submission.submit(
                        UUID.randomUUID(),
                        source("invoices", invoices),
                        source("payments", submitted),
                        7,
                        false);
        Claim claim = jobs.claim().orElseThrow();
        Request request = jobs.request(claim);
        Request processorRequest = request;
        if (defect.equals("omitted explicit link")) {
            // Generate an internally consistent result in which the eligible link is absent.
            byte[] content =
                    submitted
                            .replace("PAY-LINK,INV-1,", "PAY-LINK,UNKNOWN,")
                            .getBytes(StandardCharsets.UTF_8);
            processorRequest =
                    new Request(
                            request.version(),
                            run,
                            claim.jobId(),
                            7,
                            false,
                            request.invoices(),
                            new Input(Fingerprints.sha256(content), content));
        }
        ObjectNode response = mapper.valueToTree(processor.process(processorRequest).result());
        response.put("paymentSha256", request.payments().sha256());
        var candidate = (ObjectNode) response.path("candidates").get(0);
        switch (defect) {
            case "customer" ->
                    candidate.put("invoice_source_row", 3).put("invoice_id", "INV-OTHER");
            case "date window" ->
                    candidate.put("invoice_source_row", 4).put("invoice_id", "INV-LATE");
            case "date distance" -> candidate.put("date_distance_days", 0);
            case "partial invoice" -> {
                candidate.put("invoice_source_row", 5).put("invoice_id", "INV-PART");
                ((ObjectNode) response.path("invoiceStatus").get(3)).put("status", "unmatched");
            }
            case "invoice identity" -> {
                candidate.put("invoice_id", "INVENTED");
                ((ObjectNode) response.path("invoiceStatus").get(0)).put("invoice_id", "INVENTED");
            }
            case "payment identity" -> {
                candidate.put("payment_id", "INVENTED");
                for (var exception : response.path("exceptions")) {
                    if ("PAY-1".equals(exception.path("record_id").textValue())) {
                        ((ObjectNode) exception).put("record_id", "INVENTED");
                    }
                }
            }
            case "omitted explicit link" -> {}
            default -> throw new AssertionError(defect);
        }
        var invalid =
                new Received(
                        mapper.treeToValue(response, Result.class),
                        Fingerprints.sha256(mapper.writeValueAsBytes(response)));

        assertThatThrownBy(() -> publisher.publish(claim, validator.validate(request, invalid)))
                .isInstanceOfSatisfying(
                        ProcessingException.class,
                        error -> {
                            assertThat(error.failure().code()).isEqualTo("INVALID_RESULT");
                            jobs.fail(claim, error.failure());
                        });

        assertThat(runs.required(run).status()).isEqualTo(JobStatus.FAILED);
        assertThat(runs.detail(run).artifacts()).isEmpty();
        assertThat(runs.audit(run, 0, 10).items())
                .noneMatch(event -> event.type().equals("JOB_COMPLETED"));
        assertThat(
                        reviewOutcome(
                                run,
                                UUID.randomUUID(),
                                command(ReviewAction.APPLY_EXACT_MATCH, 0, 2L)))
                .isEqualTo("NOT_FOUND");
        for (String table :
                List.of(
                        "result_snapshot",
                        "exception_record",
                        "candidate_evidence",
                        "run_artifact",
                        "review_decision",
                        "financial_resolution")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class))
                    .as(table)
                    .isZero();
        }
    }

    @Test
    void candidateSourceValidationPreservesUnicodeAndPhysicalCsvLineNumbers() {
        requireProcessor();
        String invoices =
                "\uFEFFinvoice_id,customer_id,invoice_date,amount,currency,memo\r\n\r\n"
                        + "INV-1,Straße,2026-01-01,15.00,CAD,\"first\r\nsecond\"\r\n";
        String payments =
                "payment_id,invoice_reference,payment_date,amount,currency,customer_id,memo\r\n"
                        + "PAY-A,,2026-01-02,2.00,CAD,,\"first\r\nsecond\"\r\n\r\n"
                        + "PAY-1,,2026-01-02,15.00,CAD, STRASSE ,\r\n";
        UUID run =
                submission.submit(
                        UUID.randomUUID(),
                        source("invoices", invoices),
                        source("payments", payments),
                        7,
                        false);
        Claim claim = jobs.claim().orElseThrow();
        var request = jobs.request(claim);

        assertThat(
                        publisher.publish(
                                claim, validator.validate(request, processor.process(request))))
                .isTrue();
        var exception =
                exceptions.list(run, "PAY-1", null, null, payment, null, 0, 5).items().getFirst();
        assertThat(exception.sourceRow()).isEqualTo(5);
        var candidate = exceptions.detail(run, exception.id()).candidates().getFirst();
        assertThat(candidate.invoiceSourceRow()).isEqualTo(3);
        assertThat(
                        reviewOutcome(
                                run,
                                exception.id(),
                                command(ReviewAction.APPLY_EXACT_MATCH, 0, 3L)))
                .isEqualTo("APPLIED");
    }

    @Test
    void conflictingExplicitPaymentRemainsUnresolvedWithoutBlockingAnEligibleCandidate() {
        requireProcessor();
        String payments = PAYMENTS + "PAY-OTHER,INV-1,2026-01-02,15.00,CAD,C-2\n";
        UUID run =
                submission.submit(
                        UUID.randomUUID(),
                        source("invoices", INVOICES),
                        source("payments", payments),
                        7,
                        false);
        Claim claim = jobs.claim().orElseThrow();
        var request = jobs.request(claim);

        assertThat(
                        publisher.publish(
                                claim, validator.validate(request, processor.process(request))))
                .isTrue();
        var mismatch =
                exceptions
                        .list(run, "PAY-OTHER", "customer_mismatch", null, payment, null, 0, 5)
                        .items()
                        .getFirst();
        assertThat(exceptions.detail(run, mismatch.id()).candidates()).isEmpty();
        assertThat(runs.summary(run).metrics()).containsEntry("confirmed_payments", 0L);
        assertThat(runs.summary(run).controls())
                .filteredOn(control -> control.kind() == payment)
                .singleElement()
                .satisfies(control -> assertThat(control.unresolvedMinor()).isEqualTo("4500"));
        var candidate =
                exceptions
                        .list(run, "PAY-1", "review_candidate", null, payment, null, 0, 5)
                        .items()
                        .getFirst();
        assertThat(
                        reviewOutcome(
                                run,
                                candidate.id(),
                                command(ReviewAction.APPLY_EXACT_MATCH, 0, 2L)))
                .isEqualTo("APPLIED");
    }

    @Test
    void concurrentExactSettlementsAllowOneInvoiceClaimAndLeaveOriginalControlsIntact()
            throws Exception {
        requireProcessor();
        UUID run = completed();
        var payments = exceptions.list(run, "", null, null, payment, null, 0, 10).items();
        UUID first = payments.get(0).id();
        UUID second = payments.get(1).id();

        var outcomes =
                race(
                        () ->
                                reviewOutcome(
                                        run, first, command(ReviewAction.APPLY_EXACT_MATCH, 0, 2L)),
                        () ->
                                reviewOutcome(
                                        run,
                                        second,
                                        command(ReviewAction.APPLY_EXACT_MATCH, 0, 2L)));

        assertThat(outcomes).containsExactlyInAnyOrder("APPLIED", "ALLOCATION_CONFLICT");
        var summary = runs.summary(run);
        var control =
                summary.controls().stream()
                        .filter(row -> row.kind() == payment)
                        .findFirst()
                        .orElseThrow();
        assertThat(control.acceptedMinor()).isEqualTo("3000");
        assertThat(control.confirmedMinor()).isEqualTo("1500");
        assertThat(control.unresolvedMinor()).isEqualTo("1500");
        assertThat(control.originalUnresolvedMinor()).isEqualTo("3000");
        assertThat(summary.financialResolutions()).isEqualTo(1);
        long decisions =
                exceptions.decisions(run, first, 0, 10).total()
                        + exceptions.decisions(run, second, 0, 10).total();
        assertThat(decisions).isEqualTo(1);
        assertThat(runs.audit(run, 0, 10).items())
                .filteredOn(event -> event.resolutionId() != null)
                .hasSize(1);
        mvc.perform(
                        get("/api/v1/runs/{runId}/exceptions", run)
                                .param("kind", "invoice")
                                .param("category", "unmatched_invoice")
                                .param("state", "OPEN")
                                .param("allocated", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].allocated").value(true));
    }

    @Test
    void reviewReplayIsIdempotentAndConcurrentVersionChecksDoNotOverwriteDecisions()
            throws Exception {
        requireProcessor();
        UUID run = completed();
        UUID exception =
                exceptions
                        .list(run, "PAY-1", null, null, payment, null, 0, 10)
                        .items()
                        .getFirst()
                        .id();
        var note = command(ReviewAction.NOTE, 0, null);
        var defer = command(ReviewAction.DEFER, 0, null);
        var outcomes =
                race(
                        () -> reviewOutcome(run, exception, note),
                        () -> reviewOutcome(run, exception, defer));

        assertThat(outcomes).containsExactlyInAnyOrder("APPLIED", "STALE_REVIEW");
        Decision prior = exceptions.decisions(run, exception, 0, 10).items().getFirst();
        assertThat(review.decide(run, exception, prior.action() == note.action() ? note : defer))
                .isEqualTo(prior);
        assertThat(exceptions.decisions(run, exception, 0, 10).total()).isEqualTo(1);
        assertThatThrownBy(() -> exceptions.detail(UUID.randomUUID(), exception))
                .isInstanceOf(ApiException.class);
        assertThat(runs.summary(run).financialResolutions()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"0.9, 2", "0.0, 2", "\"0\", 2", "0, 2.9", "0, 2e0", "0, \"2\""})
    void rejectsNonIntegerFinancialCommandFieldsWithoutChangingState(
            String expectedVersion, String invoiceSourceRow) throws Exception {
        requireProcessor();
        UUID run = completed();
        UUID exception =
                exceptions
                        .list(run, "PAY-1", null, null, payment, null, 0, 10)
                        .items()
                        .getFirst()
                        .id();
        var detail = exceptions.detail(run, exception);
        var summary = runs.summary(run);
        var audit = runs.audit(run, 0, 20);
        UUID requestId = UUID.randomUUID();
        String command =
                """
                {"requestId":"%s","action":"APPLY_EXACT_MATCH","actor":"ops-reviewer",
                 "reason":"Verified source evidence.","expectedVersion":%s,"invoiceSourceRow":%s}
                """;

        mvc.perform(
                        post("/api/v1/runs/{runId}/exceptions/{id}/decisions", run, exception)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        command.formatted(
                                                requestId, expectedVersion, invoiceSourceRow)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        assertThat(exceptions.detail(run, exception)).isEqualTo(detail);
        assertThat(exceptions.decisions(run, exception, 0, 10).total()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM financial_resolution", Long.class))
                .isZero();
        assertThat(runs.summary(run)).isEqualTo(summary);
        assertThat(runs.audit(run, 0, 20)).isEqualTo(audit);

        mvc.perform(
                        post("/api/v1/runs/{runId}/exceptions/{id}/decisions", run, exception)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(command.formatted(requestId, 0, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.resolutionId").isNotEmpty());
    }

    private static void requireProcessor() {
        assumeTrue(
                System.getenv("RECONCILE_TEST_PROCESSOR_URL") != null,
                "Set RECONCILE_TEST_PROCESSOR_URL to run cross-language tests");
    }

    private UUID completed() {
        UUID run = submit(UUID.randomUUID());
        Claim claim = jobs.claim().orElseThrow();
        var request = jobs.request(claim);
        assertThat(
                        publisher.publish(
                                claim, validator.validate(request, processor.process(request))))
                .isTrue();
        return run;
    }

    private UUID submit(UUID key) {
        return submission.submit(
                key, source("invoices", INVOICES), source("payments", PAYMENTS), 7, false);
    }

    private static MockMultipartFile source(String name, String text) {
        return new MockMultipartFile(
                name, name + ".csv", "text/csv", text.getBytes(StandardCharsets.UTF_8));
    }

    private void expire(Claim job) {
        jdbc.update(
                "UPDATE processing_job SET lease_until = clock_timestamp() - interval '1 second' WHERE id = ?",
                job.jobId());
        jobs.recoverExpired();
    }

    private static ReviewCommand command(ReviewAction action, int version, Long line) {
        return new ReviewCommand(
                UUID.randomUUID(),
                action,
                version,
                "ops-reviewer",
                "Verified source evidence.",
                line);
    }

    private String reviewOutcome(UUID run, UUID id, ReviewCommand command) {
        try {
            review.decide(run, id, command);
            return "APPLIED";
        } catch (ApiException error) {
            return error.code();
        }
    }

    private static <T> Collection<T> race(Supplier<T> left, Supplier<T> right) throws Exception {
        var start = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            Future<T> first =
                    threads.submit(
                            () -> {
                                start.await();
                                return left.get();
                            });
            Future<T> second =
                    threads.submit(
                            () -> {
                                start.await();
                                return right.get();
                            });
            start.countDown();
            return java.util.List.of(
                    first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
    }
}
