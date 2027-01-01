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
import io.reconcile.workspace.finance.FinanceModels.AllocationCommand;
import io.reconcile.workspace.finance.FinanceModels.AllocationLine;
import io.reconcile.workspace.finance.FinanceModels.CreateWorkspace;
import io.reconcile.workspace.finance.FinanceModels.ReversalCommand;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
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
import tools.jackson.databind.JsonNode;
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
    @Autowired private DataSource dataSource;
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
        jdbc.execute("TRUNCATE reconciliation_workspace CASCADE");
    }

    @Test
    void upgradesExistingV3SchemaWithoutPostingLegacyRunBalances() {
        String schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure().dataSource(dataSource).schemas(schema).target("2").load().migrate();
        UUID run = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO "
                        + schema
                        + ".reconciliation_run "
                        + "(id, submission_key, request_sha256, review_window_days, ai_enabled) VALUES (?, ?, ?, 7, false)",
                run,
                UUID.randomUUID(),
                "a".repeat(64));
        jdbc.update(
                "INSERT INTO "
                        + schema
                        + ".run_input (run_id, kind, filename, sha256, content) VALUES (?, 'invoice', 'legacy.csv', ?, ?)",
                run,
                "b".repeat(64),
                INVOICES.getBytes(StandardCharsets.UTF_8));
        Flyway upgraded = Flyway.configure().dataSource(dataSource).schemas(schema).load();
        upgraded.migrate();
        upgraded.validate();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT content FROM " + schema + ".run_input WHERE run_id = ?",
                                byte[].class,
                                run))
                .isEqualTo(INVOICES.getBytes(StandardCharsets.UTF_8));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM " + schema + ".workspace_record", Long.class))
                .isZero();
    }

    @Test
    void persistentImportPreviewsMapsAndDeduplicatesWithoutOverwritingFacts() throws Exception {
        String workspace = persistentWorkspace();
        String csv = "Ref,Customer,Issued,Value,Code\nI-1,C,2026-03-01,123.45,CAD\n";
        String mapping =
                """
                {"invoice_id":"Ref","customer_id":"Customer","invoice_date":"Issued","amount":"Value","currency":"Code"}
                """;
        mvc.perform(
                        multipart(workspace + "/imports/preview")
                                .file(v4File(csv))
                                .param("kind", "invoice")
                                .param("namespace", "books")
                                .param("mapping", mapping))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(1));
        UUID request = UUID.randomUUID();
        var batch = importV4(workspace, request, "invoice", csv, mapping);
        assertThat(batch.path("result").path("accepted").asInt()).isEqualTo(1);
        assertThat(importV4(workspace, request, "invoice", csv, mapping)).isEqualTo(batch);
        assertThat(
                        importV4(workspace, UUID.randomUUID(), "invoice", csv, mapping)
                                .at("/result/duplicates")
                                .asInt())
                .isEqualTo(1);
        var conflict =
                importV4(
                        workspace,
                        UUID.randomUUID(),
                        "invoice",
                        csv.replace("123.45", "999.99"),
                        mapping);
        assertThat(conflict.at("/result/valid").asBoolean()).isFalse();
        assertThat(conflict.at("/result/issues/0/code").asText()).isEqualTo("SOURCE_CONFLICT");
        var uncertain =
                importV4(
                        workspace, UUID.randomUUID(), "invoice", csv.replace("I-1,", ","), mapping);
        assertThat(uncertain.at("/result/issues/0/code").asText()).isEqualTo("INVALID_RECORD");
        mvc.perform(get(workspace + "/imports/" + request + "/source"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(csv.getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get(workspace + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].invoiceTotal").value("12345"))
                .andExpect(jsonPath("$[0].valid").value(true));
    }

    @Test
    void postsManyToManyAndReversesAllEdgesWithExactConservation() throws Exception {
        String workspace = persistentWorkspace();
        v4Fixtures(workspace);
        UUID i1 = recordId(workspace, "invoice", "I-1");
        UUID i2 = recordId(workspace, "invoice", "I-2");
        UUID p1 = recordId(workspace, "payment", "P-1");
        UUID p2 = recordId(workspace, "payment", "P-2");
        var lines =
                List.of(
                        new AllocationLine(p1, i1, "4500"),
                        new AllocationLine(p1, i2, "2000"),
                        new AllocationLine(p2, i2, "1000"));
        long revision = previewV4(workspace, lines);
        var command =
                new AllocationCommand(
                        UUID.randomUUID(), revision, "Reviewer", "Remittance confirmed", lines);
        mvc.perform(
                        post(workspace + "/allocations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsString(command)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(3))
                .andExpect(jsonPath("$.lines[0].currency").value("CAD"))
                .andExpect(jsonPath("$.lines[0].paymentSourceId").isString())
                .andExpect(jsonPath("$.lines[0].invoiceSourceId").isString());
        mvc.perform(
                        post(workspace + "/allocations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsString(command)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(command.requestId().toString()));
        mvc.perform(get(workspace + "/records/" + i1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.status").value("SETTLED"));
        mvc.perform(get(workspace + "/records/" + p1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance.status").value("PARTIAL"));
        mvc.perform(get(workspace + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].outstanding").value("9000"))
                .andExpect(jsonPath("$[0].unapplied").value("5500"))
                .andExpect(jsonPath("$[0].allocated").value("7500"));
        var reverse =
                new ReversalCommand(
                        UUID.randomUUID(), "Reviewer", "Wrong remittance", revision + 1);
        var path = workspace + "/allocations/" + command.requestId() + "/reverse";
        mvc.perform(get(path + "/preview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balances.length()").value(4))
                .andExpect(jsonPath("$.balances[?(@.sourceId == 'P-1')].afterMinor").value("8000"));
        mvc.perform(
                        post(path)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                new ReversalCommand(
                                                        UUID.randomUUID(),
                                                        "Reviewer",
                                                        "Wrong remittance",
                                                        revision))))
                .andExpect(status().isConflict());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(
                            post(path)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(mapper.writeValueAsString(reverse)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.reversesId").value(command.requestId().toString()));
        }
        mvc.perform(get(workspace + "/records/" + i2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history.total").value(2));
        mvc.perform(get(workspace + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].allocated").value("0"))
                .andExpect(jsonPath("$[0].valid").value(true));
    }

    @Test
    void conflictingAndConcurrentAllocationsLeaveNoPartialWrite() throws Exception {
        String workspace = persistentWorkspace();
        v4Fixtures(workspace);
        UUID invoice = recordId(workspace, "invoice", "I-1");
        UUID payment = recordId(workspace, "payment", "P-1");
        UUID wrongCustomer = recordId(workspace, "invoice", "I-X");
        UUID wrongCurrency = recordId(workspace, "invoice", "I-Y");
        for (var example :
                Map.of(wrongCustomer, "CUSTOMER_MISMATCH", wrongCurrency, "CURRENCY_MISMATCH")
                        .entrySet()) {
            mvc.perform(
                            post(workspace + "/allocations/preview")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            mapper.writeValueAsString(
                                                    List.of(
                                                            new AllocationLine(
                                                                    payment, invoice, "1"),
                                                            new AllocationLine(
                                                                    payment,
                                                                    example.getKey(),
                                                                    "1")))))
                    .andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value(example.getValue()));
        }
        List<AllocationLine> lines = List.of(new AllocationLine(payment, invoice, "4500"));
        long revision = previewV4(workspace, lines);
        String first =
                mapper.writeValueAsString(
                        new AllocationCommand(
                                UUID.randomUUID(), revision, "One", "Reviewed", lines));
        String second =
                mapper.writeValueAsString(
                        new AllocationCommand(
                                UUID.randomUUID(), revision, "Two", "Reviewed", lines));
        var results = race(() -> allocateV4(workspace, first), () -> allocateV4(workspace, second));
        assertThat(results).containsExactlyInAnyOrder(200, 409);
        mvc.perform(get(workspace + "/allocations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(workspace + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].allocated").value("4500"))
                .andExpect(jsonPath("$[0].valid").value(true));
    }

    private Map<String, Object> intent(JsonNode state, UUID payment, String action) {
        return Map.of(
                "requestId",
                UUID.randomUUID(),
                "token",
                state.at("/paymentContexts/" + payment + "/token").asText(),
                "actor",
                "Rae",
                "reason",
                "Waiting for an invoice",
                "action",
                action);
    }

    @Test
    void leaveExcessIsAuditableReversibleAndIndependentOfMatching() throws Exception {
        String w = persistentWorkspace();
        importV4(w, UUID.randomUUID(), "invoice", INVOICES, "{}");
        importV4(
                w,
                UUID.randomUUID(),
                "payment",
                PAYMENTS.substring(0, PAYMENTS.indexOf("PAY-2"))
                        .replace("PAY-1,,", "PAY-1,INV-1,")
                        .replace("15.00", "20.00"),
                "{}");
        match(w, true);
        var p = recordId(w, "payment", "PAY-1");
        var before = work(w);
        String path = w + "/payments/" + p + "/reviews";
        var leave = intent(before, p, "LEAVE");
        var receipt = command(path, leave);
        assertThat(command(path, leave)).isEqualTo(receipt);
        assertThat(receipt.path("remainingMinor").asText()).isEqualTo("500");
        var after = work(w);
        assertThat(after.at("/progress/0/control")).isEqualTo(before.at("/progress/0/control"));
        assertThat(after.path("revision")).isEqualTo(before.path("revision"));
        assertThat(after.path("reviewComplete").asBoolean()).isTrue();
        assertThat(after.at("/counts/total").asInt()).isZero();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM workspace_payment_review"))
                .isInstanceOf(DataIntegrityViolationException.class);
        importV4(
                w,
                UUID.randomUUID(),
                "invoice",
                INVOICES.replace("INV-1", "Other").replace("C-1", "C-2"),
                "{}");
        importV4(
                w,
                UUID.randomUUID(),
                "invoice",
                INVOICES.replace("INV-1", "USD").replace("CAD", "USD"),
                "{}");
        match(w, true);
        assertThat(work(w).path("reviewComplete").asBoolean()).isTrue();
        command(path, intent(after, p, "REOPEN"));
        assertThat(work(w).at("/counts/total").asInt()).isOne();
        mvc.perform(
                        post(path)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsString(intent(before, p, "LEAVE"))))
                .andExpect(status().isConflict());
        command(path, intent(work(w), p, "LEAVE"));
        var group = jdbc.queryForObject("SELECT id FROM workspace_settlement", UUID.class);
        command(
                w + "/allocations/" + group + "/reverse",
                new ReversalCommand(UUID.randomUUID(), "Rae", "Correction"));
        assertThat(work(w).at("/counts/total").asInt()).isOne();
        mvc.perform(get(w + "/payment-reviews"))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[2].actor").value("Rae"));
    }

    @Test
    void onlySelectedCashIsReviewedAndNewInvoicesInvalidateOldDecisions() throws Exception {
        String w = persistentWorkspace();
        importV4(w, UUID.randomUUID(), "payment", PAYMENTS, "{}");
        var p = recordId(w, "payment", "PAY-1");
        var second = recordId(w, "payment", "PAY-2");
        var before = work(w);
        command(w + "/payments/" + p + "/reviews", intent(before, p, "LEAVE"));
        assertThat(work(w).at("/conditions/0/related/0/id").asText()).isEqualTo(second.toString());
        assertThat(work(w).path("reviewComplete").asBoolean()).isFalse();
        importV4(w, UUID.randomUUID(), "invoice", INVOICES, "{}");
        mvc.perform(
                        post(w + "/payments/" + second + "/reviews")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(intent(before, second, "LEAVE"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_REVIEW"));
        assertThat(work(w).at("/conditions/0/related").size()).isEqualTo(3);
        mvc.perform(get(w + "/payments/" + p + "/invoices"))
                .andExpect(jsonPath("$.total").value(1));
        importV4(w, UUID.randomUUID(), "invoice", INVOICES.replace("15.00", "17.00"), "{}");
        var withConflict = work(w);
        for (UUID key : List.of(p, second))
            command(w + "/payments/" + key + "/reviews", intent(withConflict, key, "LEAVE"));
        assertThat(work(w).at("/counts/blocked").asInt()).isOne();
        assertThat(work(w).path("reviewComplete").asBoolean()).isFalse();
    }

    @Test
    void leaveRequiresFreshApprovalEvenForAutomaticReferences() throws Exception {
        String w = persistentWorkspace();
        importV4(w, UUID.randomUUID(), "invoice", INVOICES, "{}");
        importV4(
                w,
                UUID.randomUUID(),
                "payment",
                PAYMENTS.substring(0, PAYMENTS.indexOf("PAY-2")).replace("PAY-1,,", "PAY-1,INV-1,"),
                "{}");
        match(w, false);
        UUID p = recordId(w, "payment", "PAY-1");
        var lines = List.of(new AllocationLine(p, recordId(w, "invoice", "INV-1"), "100"));
        var preview = command(w + "/allocations/preview", lines);
        command(w + "/payments/" + p + "/reviews", intent(work(w), p, "LEAVE"));
        assertThat(match(w, true).at("/snapshot/automaticGroups").asInt()).isZero();
        assertThat(work(w).path("reviewComplete").asBoolean()).isTrue();
        mvc.perform(
                        post(w + "/allocations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                new AllocationCommand(
                                                        UUID.randomUUID(),
                                                        preview.path("revision").asLong(),
                                                        "Jo",
                                                        "Bank",
                                                        lines))))
                .andExpect(status().isConflict());
        var fresh = command(w + "/allocations/preview", lines);
        var allocation =
                command(
                        w + "/allocations",
                        new AllocationCommand(
                                UUID.randomUUID(),
                                fresh.path("revision").asLong(),
                                "Jo",
                                "Bank",
                                lines,
                                null,
                                fresh.path("paymentReviewVersion").asLong()));
        assertThat(work(w).at("/counts/total").asInt()).isOne();
        command(
                w + "/allocations/" + allocation.path("id").asText() + "/reverse",
                new ReversalCommand(UUID.randomUUID(), "Jo", "Correction"));
        assertThat(work(w).at("/counts/total").asInt()).isOne();
    }

    @Test
    void advisoryCannotRankCashThatHasBeenLeftUnapplied() throws Exception {
        var w = persistentWorkspace();
        importV4(w, UUID.randomUUID(), "invoice", INVOICES, "{}");
        importV4(
                w,
                UUID.randomUUID(),
                "payment",
                PAYMENTS.substring(0, PAYMENTS.indexOf("PAY-2")),
                "{}");
        match(w, false);
        var initial = work(w);
        var payment = recordId(w, "payment", "PAY-1");
        var path =
                w
                        + "/exceptions/"
                        + initial.at("/conditions/0/sourceExceptionId").asText()
                        + "/advice";
        command(w + "/payments/" + payment + "/reviews", intent(initial, payment, "LEAVE"));
        mvc.perform(post(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("abstained"))
                .andExpect(jsonPath("$.reason").value("no_eligible_proposals"))
                .andExpect(jsonPath("$.ranked").isEmpty());
        assertThat(work(w).at("/progress/0/control")).isEqualTo(initial.at("/progress/0/control"));
    }

    @Test
    void directoryChangesRespectFinancialHistoryAndStaleViews() throws Exception {
        String other = persistentWorkspace();
        String path = persistentWorkspace();
        v4Fixtures(path);
        var before = work(path);
        var revision = before.path("revision").asLong();
        var edit = path + "/directory";
        var rename =
                """
                {"action":"RENAME","expectedName":"Test workspace","revision":%d,"name":"January"}
                """
                        .formatted(revision);
        mvc.perform(post(edit).contentType(MediaType.APPLICATION_JSON).content(rename))
                .andExpect(status().isOk());
        mvc.perform(post(edit).contentType(MediaType.APPLICATION_JSON).content(rename))
                .andExpect(status().isConflict());
        var archive =
                """
                {"action":"ARCHIVE","expectedName":"January","revision":%d}
                """;
        mvc.perform(
                        post(edit)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(archive.formatted(0)))
                .andExpect(status().isConflict());
        mvc.perform(
                        post(edit)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(archive.formatted(revision)))
                .andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(status().isNotFound());
        mvc.perform(get(path + "/current-work")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v4/workspaces/recent?archived=true"))
                .andExpect(jsonPath("$.items[0].name").value("January"));
        mvc.perform(get(other)).andExpect(jsonPath("$.name").value("Test workspace"));
        mvc.perform(
                        post(edit)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        archive.replace("ARCHIVE", "UNARCHIVE")
                                                .formatted(revision)))
                .andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(jsonPath("$.name").value("January"));
        var after = work(path);
        assertThat(after.path("progress")).isEqualTo(before.path("progress"));
        assertThat(after.path("revision").asLong()).isEqualTo(revision);
    }

    private String persistentWorkspace() throws Exception {
        String path = "/api/v4/workspaces";
        UUID id = UUID.randomUUID();
        mvc.perform(
                        post(path)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                new CreateWorkspace(id, "Test workspace"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()));
        return path + "/" + id;
    }

    private JsonNode work(String workspace) throws Exception {
        var result =
                mvc.perform(get(workspace + "/current-work"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.version").value(1))
                        .andReturn()
                        .getResponse();
        var snapshot = mapper.readTree(result.getContentAsString());
        var counts = snapshot.path("counts");
        assertThat(snapshot.path("conditions").size())
                .isEqualTo(counts.path("total").asInt())
                .isEqualTo(
                        counts.path("actionable").asInt()
                                + counts.path("blocked").asInt()
                                + counts.path("unassessed").asInt());
        for (var currency : snapshot.path("progress")) {
            var control = currency.path("control");
            assertThat(control.path("valid").asBoolean()).isTrue();
            var allocated = new java.math.BigInteger(control.path("allocated").asText());
            assertThat(
                            allocated
                                    .add(
                                            new java.math.BigInteger(
                                                    control.path("unapplied").asText()))
                                    .toString())
                    .isEqualTo(control.path("paymentTotal").asText());
            assertThat(
                            allocated
                                    .add(
                                            new java.math.BigInteger(
                                                    control.path("outstanding").asText()))
                                    .toString())
                    .isEqualTo(control.path("invoiceTotal").asText());
        }
        return snapshot;
    }

    private JsonNode command(String path, Object body) throws Exception {
        return mapper.readTree(
                mvc.perform(
                                post(path)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(mapper.writeValueAsString(body)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private JsonNode match(String workspace, boolean automatic) throws Exception {
        return command(
                workspace + "/runs",
                Map.of(
                        "requestId",
                        UUID.randomUUID(),
                        "windowDays",
                        30,
                        "autoReferences",
                        automatic));
    }

    @Test
    void manualOriginIsEvidenceOnlyAndReversalReopensCashAfterEmptyRun() throws Exception {
        String workspace = persistentWorkspace();
        assertThat(work(workspace).path("assessment").asText()).isEqualTo("EMPTY");
        mvc.perform(
                        post(workspace + "/runs")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                Map.of(
                                                        "requestId",
                                                        UUID.randomUUID(),
                                                        "windowDays",
                                                        30))))
                .andExpect(status().is4xxClientError());
        importV4(workspace, UUID.randomUUID(), "invoice", INVOICES, "{}");
        assertThat(work(workspace).at("/counts/total").asInt()).isZero();
        importV4(
                workspace,
                UUID.randomUUID(),
                "payment",
                PAYMENTS.substring(0, PAYMENTS.indexOf("PAY-2")),
                "{}");
        var initial = work(workspace);
        assertThat(initial.path("runCoverage").asText()).isEqualTo("NO_RUN");
        assertThat(initial.at("/conditions/0/proposals/0/id").isNull()).isTrue();
        var run = match(workspace, true);
        var open = work(workspace).at("/conditions/0");
        var source = UUID.fromString(open.path("sourceExceptionId").asText());
        var paymentId = recordId(workspace, "payment", "PAY-1");
        var invoiceId = recordId(workspace, "invoice", "INV-1");
        var lines = List.of(new AllocationLine(paymentId, invoiceId, "500"));
        long revision = previewV4(workspace, lines);
        assertThat(work(workspace).at("/conditions/0")).isEqualTo(open);
        var partial =
                new AllocationCommand(UUID.randomUUID(), revision, "Tester", "Part", lines, source);
        var unrelated =
                new AllocationCommand(
                        UUID.randomUUID(), revision, "Tester", "Part", lines, UUID.randomUUID());
        mvc.perform(
                        post(workspace + "/allocations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsString(unrelated)))
                .andExpect(status().is4xxClientError())
                .andExpect(jsonPath("$.code").value("INVALID_ORIGIN"));
        var posted = command(workspace + "/allocations", partial);
        assertThat(posted.path("sourceExceptionId").asText()).isEqualTo(source.toString());
        assertThat(command(workspace + "/allocations", partial)).isEqualTo(posted);
        var changedOrigin =
                new AllocationCommand(partial.requestId(), revision, "Tester", "Part", lines);
        mvc.perform(
                        post(workspace + "/allocations")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(mapper.writeValueAsString(changedOrigin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REQUEST_CONFLICT"));
        var remaining = work(workspace);
        assertThat(remaining.path("newRecordsSinceRun").asBoolean(true)).isFalse();
        assertThat(remaining.at("/conditions/0/related/0/remainingMinor").asText())
                .isEqualTo("1000");
        assertThat(remaining.at("/conditions/0/proposals/0/lines/0/amountMinor").asText())
                .isEqualTo("1000");
        assertThat(remaining.at("/conditions/0/proposals/0/id").isNull()).isTrue();
        var finalLines = List.of(new AllocationLine(paymentId, invoiceId, "1000"));
        var full =
                new AllocationCommand(
                        UUID.randomUUID(),
                        previewV4(workspace, finalLines),
                        "Tester",
                        "Rest",
                        finalLines);
        command(workspace + "/allocations", full);
        assertThat(work(workspace).at("/counts/total").asInt()).isZero();
        mvc.perform(get(workspace + "/runs/" + run.path("id").asText() + "/exceptions"))
                .andExpect(jsonPath("$.items[0].reviewState").value("OPEN"))
                .andExpect(jsonPath("$.items[0].related[0].remainingMinor").value("1500"));
        assertThat(match(workspace, true).at("/snapshot/exceptions").asInt()).isZero();
        command(
                workspace + "/allocations/" + full.requestId() + "/reverse",
                new ReversalCommand(UUID.randomUUID(), "Tester", "Correction"));
        var restored = work(workspace);
        assertThat(restored.path("runCoverage").asText()).isEqualTo("STALE");
        assertThat(restored.at("/counts/total").asInt()).isOne();
        assertThat(restored.path("reviews").asInt()).isZero();
        assertThat(restored.at("/progress/0/payments/PARTIAL").asInt()).isOne();
        assertThat(restored.at("/progress/0/control/unapplied").asText()).isEqualTo("1000");
    }

    @Test
    void nonFinancialChangesAndAutomaticExcessSurviveDismissalAndReversal() throws Exception {
        String workspace = persistentWorkspace();
        String cash =
                """
                payment_id,invoice_reference,payment_date,amount,currency,customer_id
                PAY-1,INV-1,2026-01-02,20.00,CAD,C-1
                """;
        importV4(workspace, UUID.randomUUID(), "payment", cash, "{}");
        assertThat(work(workspace).at("/counts/categories/REFERENCE_UNRESOLVED").asInt()).isOne();
        importV4(workspace, UUID.randomUUID(), "invoice", INVOICES, "{}");
        var eligible = work(workspace);
        assertThat(eligible.at("/progress/0/control/allocated").asText()).isEqualTo("0");
        assertThat(eligible.at("/counts/categories/REFERENCE_REVIEW").asInt()).isOne();
        match(workspace, false);
        var original = work(workspace);
        var source = original.at("/conditions/0/sourceExceptionId").asText();
        command(
                workspace + "/exceptions/" + source + "/reviews",
                Map.of(
                        "requestId",
                        UUID.randomUUID(),
                        "action",
                        "DISMISS",
                        "actor",
                        "Reviewer",
                        "reason",
                        "Check later"));
        importV4(workspace, UUID.randomUUID(), "invoice", INVOICES, "{}");
        importV4(workspace, UUID.randomUUID(), "invoice", INVOICES.replace("15.00", "17.00"), "{}");
        var after = work(workspace);
        assertThat(after.path("revision")).isEqualTo(original.path("revision"));
        assertThat(after.path("imports").asInt()).isEqualTo(4);
        assertThat(after.path("reviews").asInt()).isOne();
        assertThat(after.at("/counts/categories/IMPORT_CONFLICT").asInt()).isOne();
        assertThat(after.at("/conditions/0/proposals").size()).isZero();
        assertThat(after.at("/progress/0/control/unapplied").asText()).isEqualTo("2000");
        assertThat(match(workspace, true).at("/snapshot/exceptions").asInt()).isZero();
        var residual = work(workspace);
        assertThat(residual.at("/counts/categories/UNAPPLIED_OVERPAYMENT").asInt()).isOne();
        assertThat(residual.at("/counts/categories/IMPORT_CONFLICT").asInt()).isOne();
        assertThat(residual.at("/progress/0/control/unapplied").asText()).isEqualTo("500");
        var download =
                mvc.perform(get(workspace + "/current-work?download=true"))
                        .andExpect(header().exists("Content-Disposition"))
                        .andReturn()
                        .getResponse();
        var exported = mapper.readTree(download.getContentAsString());
        assertThat(exported.path("conditions")).isEqualTo(residual.path("conditions"));
        assertThat(exported.path("progress")).isEqualTo(residual.path("progress"));
        UUID operation = jdbc.queryForObject("SELECT id FROM workspace_settlement", UUID.class);
        command(
                workspace + "/allocations/" + operation + "/reverse",
                new ReversalCommand(UUID.randomUUID(), "Reviewer", "Wrong advice"));
        assertThat(work(workspace).at("/counts/categories/REFERENCE_REVIEW").asInt()).isOne();
        assertThat(match(workspace, true).at("/snapshot/automaticGroups").asInt()).isZero();
    }

    @Test
    void independentMultiLinePostingPreservesClosedEvidenceAndCurrencySeparation()
            throws Exception {
        String workspace = persistentWorkspace();
        importV4(
                workspace,
                UUID.randomUUID(),
                "invoice",
                INVOICES + "I-USD,C-1,2026-01-01,25.00,USD\n",
                "{}");
        importV4(
                workspace,
                UUID.randomUUID(),
                "payment",
                """
                payment_id,invoice_reference,payment_date,amount,currency,customer_id
                P-A,I-USD,2026-01-02,5.00,CAD,C-1
                P-B,,2026-01-02,5.00,CAD,
                P-C,INV-1,2026-01-02,10.00,CAD,C-1
                P-D,INV-1,2026-01-02,10.00,CAD,C-1
                """,
                "{}");
        match(workspace, true);
        var before = work(workspace);
        assertThat(before.at("/counts/categories/COMPETING_REFERENCES").asInt()).isEqualTo(2);
        UUID invoice = recordId(workspace, "invoice", "INV-1");
        var lines =
                List.of(
                        new AllocationLine(recordId(workspace, "payment", "P-A"), invoice, "500"),
                        new AllocationLine(recordId(workspace, "payment", "P-B"), invoice, "500"),
                        new AllocationLine(recordId(workspace, "payment", "P-C"), invoice, "500"));
        command(
                workspace + "/allocations",
                new AllocationCommand(
                        UUID.randomUUID(),
                        previewV4(workspace, lines),
                        "Tester",
                        "Independent",
                        lines));
        var after = work(workspace);
        assertThat(after.at("/counts/categories/REFERENCE_CONTRADICTION").asInt()).isOne();
        assertThat(after.at("/counts/categories/MISSING_EVIDENCE").asInt()).isOne();
        assertThat(after.at("/counts/categories/REFERENCE_UNAVAILABLE").asInt()).isOne();
        assertThat(after.at("/counts/categories/UNAPPLIED_OVERPAYMENT").asInt()).isOne();
        assertThat(after.at("/progress/0/payments/ALLOCATED").asInt()).isEqualTo(2);
        assertThat(after.at("/progress/0/control/unapplied").asText()).isEqualTo("1500");
        assertThat(after.at("/progress/1/control/outstanding").asText()).isEqualTo("2500");
        assertThat(after.at("/progress/1/counts/total").asInt()).isZero();
    }

    @Test
    void limitedSearchKeepsEveryRecordAndAvailableLookupCountsBeforePaging() throws Exception {
        String workspace = persistentWorkspace();
        StringBuilder invoices = new StringBuilder(INVOICES);
        StringBuilder payments =
                new StringBuilder(
                        "payment_id,invoice_reference,payment_date,amount,currency,customer_id\n");
        for (int i = 10; i <= 85; i++) {
            invoices.append("N" + i + ",green,2026-01-01,10.00,CAD\n");
            if (i < 35) payments.append("P" + i + ",N" + i + ",2026-01-02,10.00,CAD,green\n");
        }
        payments.append("P35,N35,2026-01-02,5.00,CAD,green\nP36,,2026-01-02,5.00,CAD,green\n");
        importV4(workspace, UUID.randomUUID(), "invoice", invoices.toString(), "{}");
        importV4(workspace, UUID.randomUUID(), "payment", payments.toString(), "{}");
        match(workspace, true);
        var limited = work(workspace);
        assertThat(limited.path("runCoverage").asText()).isEqualTo("LIMITED");
        assertThat(limited.at("/counts/unassessed").asInt()).isOne();
        assertThat(limited.at("/conditions/0/related").size()).isEqualTo(52);
        for (int page : List.of(0, 1, 2)) {
            mvc.perform(
                            get(workspace + "/records")
                                    .param("kind", "invoice")
                                    .param("status", "AVAILABLE")
                                    .param("search", "GREEN")
                                    .param("page", Integer.toString(page)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(51))
                    .andExpect(jsonPath("$.items[0].sourceId").value("N" + (35 + page * 25)))
                    .andExpect(
                            jsonPath("$.items[0].status")
                                    .value(page == 0 ? "PARTIAL" : "OUTSTANDING"));
        }
    }

    @Test
    void downloadsExactSeparatedReportsAndFiltersBeforePaging() throws Exception {
        String workspace = persistentWorkspace();
        v4Fixtures(workspace);
        importV4(
                workspace,
                UUID.randomUUID(),
                "invoice",
                "invoice_id,customer_id,invoice_date,amount,currency\n\"=1+2,xx\",@SUM,2026-01-01,90071992547409.93,USD\n",
                "{}");
        var invoices =
                mvc.perform(get(workspace + "/reports/invoices.csv"))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString(StandardCharsets.UTF_8);
        assertThat(invoices).contains("\"'=1+2,xx\"", "\"'@sum\"", "90071992547409.93");
        mvc.perform(get(workspace + "/register?kind=invoice&currency=USD"))
                .andExpect(jsonPath("$.records.total").value(2));
        for (String report : List.of("payments", "allocations", "work", "summary")) {
            mvc.perform(get(workspace + "/reports/" + report + ".csv"))
                    .andExpect(status().isOk())
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .header()
                                    .string("Cache-Control", "no-store"));
        }
        assertThat(work(workspace).path("revision").asLong()).isEqualTo(3);
        assertThat(work(workspace).path("newRecordsSinceRun").asBoolean()).isTrue();
        mvc.perform(get("/api/v4/workspaces/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].lastActivity").exists());
    }

    private void v4Fixtures(String workspace) throws Exception {
        importV4(
                workspace,
                UUID.randomUUID(),
                "invoice",
                """
                invoice_id,customer_id,invoice_date,amount,currency
                I-1,C,2026-01-01,45.00,CAD
                I-2,C,2026-01-02,60.00,CAD
                I-X,X,2026-01-02,60.00,CAD
                I-Y,C,2026-01-02,60.00,USD
                """,
                "{}");
        importV4(
                workspace,
                UUID.randomUUID(),
                "payment",
                """
                payment_id,customer_id,payment_date,amount,currency
                P-1,C,2026-01-03,80.00,CAD
                P-2,C,2026-01-03,50.00,CAD
                """,
                "{}");
    }

    private tools.jackson.databind.JsonNode importV4(
            String workspace, UUID request, String kind, String csv, String mapping)
            throws Exception {
        return mapper.readTree(
                mvc.perform(
                                multipart(workspace + "/imports")
                                        .file(v4File(csv))
                                        .header("Idempotency-Key", request)
                                        .param("kind", kind)
                                        .param("namespace", "books")
                                        .param("mapping", mapping))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
    }

    private static MockMultipartFile v4File(String csv) {
        return new MockMultipartFile(
                "file", "source.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
    }

    private UUID recordId(String workspace, String kind, String source) throws Exception {
        var result =
                mvc.perform(get(workspace + "/records").param("kind", kind).param("search", source))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.total").value(1))
                        .andReturn();
        return UUID.fromString(
                mapper.readTree(result.getResponse().getContentAsString())
                        .at("/items/0/id")
                        .asText());
    }

    private long previewV4(String workspace, List<AllocationLine> lines) throws Exception {
        var result =
                mvc.perform(
                                post(workspace + "/allocations/preview")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(mapper.writeValueAsString(lines)))
                        .andExpect(status().isOk())
                        .andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).path("revision").asLong();
    }

    private int allocateV4(String workspace, String body) {
        try {
            return mvc.perform(
                            post(workspace + "/allocations")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                    .andReturn()
                    .getResponse()
                    .getStatus();
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    @Test
    void reconcilesAcrossBatchesAndRoutesAmbiguousGroupsToReviewedDecisions() throws Exception {
        String workspace = persistentWorkspace();
        importV4(
                workspace,
                UUID.randomUUID(),
                "invoice",
                """
                invoice_id,customer_id,invoice_date,amount,currency
                IN-A,ref,2026-01-01,40.00,CAD
                IN-B,ref,2026-01-01,60.00,CAD
                AM-A,amb,2026-01-01,30.00,CAD
                AM-B,amb,2026-01-01,30.00,CAD
                """,
                "{}");
        importV4(
                workspace,
                UUID.randomUUID(),
                "payment",
                """
                payment_id,customer_id,payment_date,amount,currency,invoice_reference
                PM-REF,ref,2026-01-02,100.00,CAD,IN-A;IN-B
                PM-AMB,amb,2026-01-02,30.00,CAD,
                """,
                "{}");
        String run = UUID.randomUUID().toString();
        var payload =
                mapper.writeValueAsString(
                        Map.of("requestId", run, "windowDays", 30, "autoReferences", true));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(
                            post(workspace + "/runs")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.snapshot.automaticAllocations").value(2))
                    .andExpect(jsonPath("$.snapshot.automaticGroups").value(1));
        }
        var queue =
                mvc.perform(
                                get(workspace + "/runs/" + run + "/exceptions")
                                        .param("search", "PM-AMB"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.items[0].category").value("AMBIGUOUS_GROUP"))
                        .andExpect(jsonPath("$.items[0].proposals.length()").value(2))
                        .andReturn();
        var item = mapper.readTree(queue.getResponse().getContentAsString()).at("/items/0");
        String exception = workspace + "/exceptions/" + item.path("id").asText() + "/reviews";
        var first = item.at("/proposals/0");
        var second = item.at("/proposals/1");
        mvc.perform(
                        post(exception)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                Map.of(
                                                        "requestId",
                                                        UUID.randomUUID(),
                                                        "action",
                                                        "REJECT",
                                                        "proposalId",
                                                        first.path("id").asText(),
                                                        "actor",
                                                        "Reviewer",
                                                        "reason",
                                                        "Different invoice listed on remittance"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultingState").value("OPEN"));
        var preview =
                mvc.perform(
                                post(workspace + "/allocations/preview")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(second.path("lines").toString()))
                        .andExpect(status().isOk())
                        .andReturn();
        long revision =
                mapper.readTree(preview.getResponse().getContentAsString())
                        .path("revision")
                        .asLong();
        var approval =
                mapper.writeValueAsString(
                        Map.of(
                                "requestId",
                                UUID.randomUUID(),
                                "action",
                                "CONFIRM",
                                "proposalId",
                                second.path("id").asText(),
                                "actor",
                                "Reviewer",
                                "reason",
                                "Verified remittance",
                                "expectedRevision",
                                revision));
        mvc.perform(post(exception).contentType(MediaType.APPLICATION_JSON).content(approval))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultingState").value("CONFIRMED"));
        mvc.perform(get(workspace + "/reviews"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get(workspace + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].allocated").value("13000"));
    }

    @Test
    void rejectedReferenceCannotPostAutomaticallyInALaterRun() throws Exception {
        String workspace = persistentWorkspace();
        importV4(workspace, UUID.randomUUID(), "invoice", INVOICES, "{}");
        importV4(
                workspace,
                UUID.randomUUID(),
                "payment",
                """
                payment_id,invoice_reference,payment_date,amount,currency,customer_id
                PAY-1,INV-1,2026-01-02,15.00,CAD,C-1
                """,
                "{}");
        UUID run = UUID.randomUUID();
        mvc.perform(
                        post(workspace + "/runs")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                Map.of(
                                                        "requestId",
                                                        run,
                                                        "windowDays",
                                                        30,
                                                        "autoReferences",
                                                        false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.snapshot.automaticGroups").value(0));
        var response =
                mvc.perform(get(workspace + "/runs/" + run + "/exceptions"))
                        .andExpect(status().isOk())
                        .andReturn();
        var item = mapper.readTree(response.getResponse().getContentAsString()).at("/items/0");
        mvc.perform(
                        post(workspace + "/exceptions/" + item.path("id").asText() + "/reviews")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                Map.of(
                                                        "requestId",
                                                        UUID.randomUUID(),
                                                        "action",
                                                        "REJECT",
                                                        "proposalId",
                                                        item.at("/proposals/0/id").asText(),
                                                        "actor",
                                                        "Reviewer",
                                                        "reason",
                                                        "Mistyped remittance"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultingState").value("REJECTED"));
        mvc.perform(
                        post(workspace + "/runs")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        mapper.writeValueAsString(
                                                Map.of(
                                                        "requestId",
                                                        UUID.randomUUID(),
                                                        "windowDays",
                                                        30,
                                                        "autoReferences",
                                                        true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.snapshot.automaticGroups").value(0))
                .andExpect(jsonPath("$.snapshot.exceptions").value(1));
    }

    @Test
    void databaseRejectsHistoryMutationAndRollsBackAnOverallocatedGroup() throws Exception {
        String path = persistentWorkspace();
        v4Fixtures(path);
        UUID workspace = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
        UUID invoice = recordId(path, "invoice", "I-1");
        UUID payment = recordId(path, "payment", "P-1");
        UUID other = recordId(path, "invoice", "I-2");
        UUID group = UUID.randomUUID();
        var transaction =
                new org.springframework.transaction.support.TransactionTemplate(
                        new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                                dataSource));
        assertThatThrownBy(
                        () ->
                                transaction.executeWithoutResult(
                                        status -> {
                                            jdbc.update(
                                                    """
                    INSERT INTO workspace_settlement (workspace_id, id, request_sha256, type, actor, reason)
                    VALUES (?, ?, ?, 'MANUAL', 'Tester', 'Atomicity test')
                    """,
                                                    workspace,
                                                    group,
                                                    "a".repeat(64));
                                            String insert =
                                                    """
                    INSERT INTO workspace_allocation (workspace_id, settlement_id, settlement_type, payment_id, invoice_id, currency, amount_minor)
                    VALUES (?, ?, 'MANUAL', ?, ?, 'CAD', ?)
                    """;
                                            jdbc.update(
                                                    insert, workspace, group, payment, invoice,
                                                    4500);
                                            jdbc.update(
                                                    insert, workspace, group, payment, other, 3501);
                                        }))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM workspace_settlement WHERE workspace_id = ?",
                                Long.class,
                                workspace))
                .isZero();
        assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "UPDATE workspace_record SET total_minor = 1800 WHERE workspace_id = ? AND id = ?",
                                        workspace,
                                        invoice))
                .isInstanceOf(DataIntegrityViolationException.class);
        mvc.perform(get(path + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].allocated").value("0"))
                .andExpect(jsonPath("$[0].valid").value(true));
    }

    @Test
    void seedsADemoFromTheCurrentSchemaAndReopensWithoutReplayingHistory() throws Exception {
        String demo = "/api/v4/workspaces/demo";
        var first =
                mvc.perform(post(demo))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.name").value("Sample workspace"))
                        .andReturn();
        var workspace = mapper.readTree(first.getResponse().getContentAsString());
        var path = "/api/v4/workspaces/" + workspace.path("id").asText();
        mvc.perform(post(demo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(workspace.path("revision").asInt()));
        mvc.perform(get(path + "/imports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4));
        mvc.perform(get(path + "/runs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get(path + "/allocations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(10));
        mvc.perform(get(path + "/controls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].allocated").value("55000"))
                .andExpect(jsonPath("$[0].valid").value(true))
                .andExpect(jsonPath("$[1].allocated").value("5500"))
                .andExpect(jsonPath("$[1].valid").value(true));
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
