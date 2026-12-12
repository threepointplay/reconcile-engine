package io.reconcile.workspace.processing;

import io.reconcile.workspace.persistence.Fingerprints;
import io.reconcile.workspace.processing.ProcessingContract.Artifact;
import io.reconcile.workspace.processing.ProcessingContract.Received;
import io.reconcile.workspace.processing.ProcessingContract.Request;
import io.reconcile.workspace.processing.ProcessingContract.Result;
import java.math.BigInteger;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies the result envelope, publication evidence, and aggregate conservation. DuckDB owns
 * matching rules. These checks protect Java's import boundary and resolution preconditions.
 */
@Component
public class ResultValidator {

    private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]{0,38})");
    private static final Set<String> REPORTS =
            Set.of(
                    "summary.csv",
                    "control_totals.csv",
                    "matches.csv",
                    "invoice_status.csv",
                    "exceptions.csv",
                    "review_candidates.csv",
                    "report.html");
    private static final Set<String> CANDIDATE_CATEGORIES =
            Set.of("review_candidate", "ambiguous_candidates");
    private static final Set<String> UNRESOLVED_PAYMENT_CATEGORIES =
            Set.of(
                    "review_candidate",
                    "ambiguous_candidates",
                    "missing_reference",
                    "overpaid_payment",
                    "invalid_reference",
                    "invalid_invoice_record",
                    "ambiguous_invoice_reference",
                    "currency_mismatch");
    private static final Set<String> METRICS =
            Set.of(
                    "accepted_invoices",
                    "accepted_payments",
                    "ambiguous_records",
                    "confirmed_payments",
                    "duplicate_groups",
                    "duplicate_records",
                    "fully_settled_invoices",
                    "invalid_records",
                    "invoice_count",
                    "overpaid_invoice_groups",
                    "overpaid_payments",
                    "partially_settled_invoices",
                    "payment_count",
                    "unmatched_invoices",
                    "unmatched_payments",
                    "unresolved_payments");

    private final ObjectMapper mapper;

    public ResultValidator(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public static final class Validated {

        private final Received received;
        private final Map<String, Long> summary;
        private final List<CandidateEvidence> candidates;

        private Validated(
                Received received, Map<String, Long> summary, List<CandidateEvidence> candidates) {
            this.received = received;
            this.summary = Map.copyOf(summary);
            this.candidates = List.copyOf(candidates);
        }

        public Received received() {
            return received;
        }

        public Map<String, Long> summary() {
            return summary;
        }

        List<CandidateEvidence> candidates() {
            return candidates;
        }
    }

    record CandidateEvidence(
            long paymentRow,
            long invoiceRow,
            String currency,
            long amountMinor,
            JsonNode payload) {}

    public Validated validate(Request request, Received received) {
        Result result = received.result();
        require(
                result != null
                        && result.version() == ProcessingContract.VERSION
                        && request.runId().equals(result.runId())
                        && request.jobId().equals(result.jobId())
                        && request.invoices().sha256().equals(result.invoiceSha256())
                        && request.payments().sha256().equals(result.paymentSha256())
                        && request.reviewWindowDays() == result.reviewWindowDays()
                        && Objects.equals(request.aiEnabled(), result.aiEnabled()));
        require(
                result.summary() != null
                        && result.controlTotals() != null
                        && result.matches() != null
                        && result.invoiceStatus() != null
                        && result.exceptions() != null
                        && result.candidates() != null
                        && result.advisory() != null
                        && result.artifacts() != null);
        require(request.aiEnabled() || result.advisory().isEmpty());

        Map<String, Long> summary = new HashMap<>();
        for (JsonNode metric : result.summary()) {
            require(summary.put(text(metric, "metric"), nonnegative(metric, "count")) == null);
        }
        require(summary.keySet().equals(METRICS));
        require(summary.get("confirmed_payments") == result.matches().size());
        require(summary.get("accepted_invoices") == result.invoiceStatus().size());

        Map<Long, JsonNode> invoices = keyed(result.invoiceStatus(), "source_row");
        Set<Long> matchedPayments = new HashSet<>();
        Map<String, BigInteger> amounts = new HashMap<>();
        Map<Long, BigInteger> invoiceAmounts = new HashMap<>();
        for (JsonNode match : result.matches()) {
            long paymentRow = sourceRow(match, "payment_source_row");
            long invoiceRow = sourceRow(match, "invoice_source_row");
            String currency = currency(match);
            BigInteger amount = money(match, "confirmed_payment_minor");
            JsonNode invoice = invoices.get(invoiceRow);
            require(
                    matchedPayments.add(paymentRow)
                            && amount.signum() > 0
                            && invoice != null
                            && currency.equals(currency(invoice)));
            amounts.merge(currency, amount, BigInteger::add);
            invoiceAmounts.merge(invoiceRow, amount, BigInteger::add);
        }
        for (var entry : invoices.entrySet()) {
            JsonNode invoice = entry.getValue();
            BigInteger amount = money(invoice, "invoice_minor");
            BigInteger confirmed = money(invoice, "confirmed_payment_minor");
            BigInteger outstanding = nullableMoney(invoice, "outstanding_minor");
            require(
                    amount.signum() > 0
                            && confirmed.signum() >= 0
                            && confirmed.equals(
                                    invoiceAmounts.getOrDefault(entry.getKey(), BigInteger.ZERO)));
            if ("overpaid".equals(text(invoice, "status"))) {
                require(
                        outstanding == null
                                && confirmed.signum() == 0
                                && money(invoice, "overpayment_minor").signum() > 0);
            } else {
                require(
                        outstanding != null
                                && outstanding.signum() >= 0
                                && amount.equals(confirmed.add(outstanding)));
            }
        }

        Map<Long, JsonNode> payments = validateExceptions(result.exceptions(), matchedPayments);
        Map<String, BigInteger> unresolvedAmounts = new HashMap<>();
        for (JsonNode payment : payments.values()) {
            if (UNRESOLVED_PAYMENT_CATEGORIES.contains(text(payment, "category"))) {
                BigInteger amount = money(payment, "amount_minor");
                require(amount.signum() > 0);
                unresolvedAmounts.merge(currency(payment), amount, BigInteger::add);
            }
        }
        validateControls(result.controlTotals(), amounts, unresolvedAmounts, summary);
        Map<Long, Set<Long>> eligible = new HashMap<>();
        List<CandidateEvidence> candidates =
                validateCandidates(request, result.candidates(), payments, invoices, eligible);
        validateAdvisory(result.advisory(), payments, eligible);
        validateArtifacts(result.artifacts(), request.aiEnabled());
        return new Validated(received, summary, candidates);
    }

    private static void validateControls(
            List<JsonNode> controls,
            Map<String, BigInteger> matched,
            Map<String, BigInteger> unresolvedAmounts,
            Map<String, Long> summary) {
        Set<ControlKey> keys = new HashSet<>();
        Set<String> paymentCurrencies = new HashSet<>();
        long invoiceCount = 0;
        long paymentCount = 0;
        long acceptedInvoices = 0;
        long acceptedPayments = 0;
        long confirmed = 0;
        long unresolved = 0;
        for (JsonNode row : controls) {
            String kind = text(row, "record_kind");
            String currency = nullableText(row, "currency");
            require(
                    Set.of("invoice", "payment").contains(kind)
                            && keys.add(new ControlKey(kind, currency)));
            BigInteger raw = nullableMoney(row, "raw_minor");
            BigInteger acceptedMinor = money(row, "accepted_minor");
            BigInteger invalidMinor = money(row, "invalid_minor");
            BigInteger duplicateMinor = money(row, "duplicate_minor");
            require(
                    (raw == null ? BigInteger.ZERO : raw)
                            .equals(acceptedMinor.add(invalidMinor).add(duplicateMinor)));

            long records = nonnegative(row, "raw_records");
            long accepted = nonnegative(row, "accepted_records");
            require(
                    records
                            == accepted
                                    + nonnegative(row, "invalid_records")
                                    + nonnegative(row, "duplicate_records"));
            require(
                    records
                            == nonnegative(row, "raw_quantified_records")
                                    + nonnegative(row, "raw_unquantified_records"));

            if (kind.equals("payment")) {
                BigInteger confirmedMinor = money(row, "confirmed_minor");
                BigInteger unresolvedMinor = money(row, "unresolved_minor");
                long confirmedRecords = nonnegative(row, "confirmed_records");
                long unresolvedRecords = nonnegative(row, "unresolved_records");
                BigInteger matchedMinor =
                        currency == null
                                ? BigInteger.ZERO
                                : matched.getOrDefault(currency, BigInteger.ZERO);
                BigInteger exceptionMinor =
                        currency == null
                                ? BigInteger.ZERO
                                : unresolvedAmounts.getOrDefault(currency, BigInteger.ZERO);
                require(
                        accepted == confirmedRecords + unresolvedRecords
                                && confirmedMinor.signum() >= 0
                                && unresolvedMinor.signum() >= 0
                                && acceptedMinor.equals(confirmedMinor.add(unresolvedMinor))
                                && confirmedMinor.equals(matchedMinor)
                                && unresolvedMinor.equals(exceptionMinor));
                paymentCount += records;
                acceptedPayments += accepted;
                confirmed += confirmedRecords;
                unresolved += unresolvedRecords;
                paymentCurrencies.add(currency);
            } else {
                invoiceCount += records;
                acceptedInvoices += accepted;
            }
        }
        require(
                paymentCurrencies.containsAll(matched.keySet())
                        && paymentCurrencies.containsAll(unresolvedAmounts.keySet())
                        && invoiceCount == summary.get("invoice_count")
                        && paymentCount == summary.get("payment_count")
                        && acceptedInvoices == summary.get("accepted_invoices")
                        && acceptedPayments == summary.get("accepted_payments")
                        && confirmed == summary.get("confirmed_payments")
                        && unresolved == summary.get("unresolved_payments"));
    }

    private Map<Long, JsonNode> validateExceptions(List<JsonNode> rows, Set<Long> matches) {
        Map<Long, JsonNode> payments = new HashMap<>();
        Set<Long> invoices = new HashSet<>();
        for (JsonNode row : rows) {
            long line = sourceRow(row, "source_row");
            text(row, "category");
            text(row, "explanation");
            JsonNode original = jsonField(row, "raw_record");
            require(
                    original.isObject()
                            && original.path("fields").isObject()
                            && original.path("extra_fields").isArray());
            nullableText(row, "record_id");
            nullableText(row, "raw_currency");
            nullableText(row, "currency");
            nullableMoney(row, "amount_minor");

            switch (text(row, "record_kind")) {
                case "invoice" -> require(invoices.add(line));
                case "payment" ->
                        require(!matches.contains(line) && payments.put(line, row) == null);
                default -> throw ProcessingException.invalidResult();
            }
        }
        return payments;
    }

    private List<CandidateEvidence> validateCandidates(
            Request request,
            List<JsonNode> candidates,
            Map<Long, JsonNode> payments,
            Map<Long, JsonNode> invoices,
            Map<Long, Set<Long>> eligible) {
        List<CandidateEvidence> validated = new ArrayList<>(candidates.size());
        // Runs without candidates do not need a second read of the submitted CSVs.
        CandidateSources sources = candidates.isEmpty() ? null : CandidateSources.read(request);
        for (JsonNode candidate : candidates) {
            long paymentRow = sourceRow(candidate, "payment_source_row");
            long invoiceRow = sourceRow(candidate, "invoice_source_row");
            JsonNode payment = payments.get(paymentRow);
            JsonNode invoice = invoices.get(invoiceRow);
            BigInteger amount = money(candidate, "amount_minor");
            String currency = currency(candidate);
            var paymentSource = sources.payments().get(paymentRow);
            var invoiceSource = sources.invoices().get(invoiceRow);
            require(
                    payment != null
                            && invoice != null
                            && paymentSource != null
                            && invoiceSource != null
                            && CANDIDATE_CATEGORIES.contains(text(payment, "category"))
                            && currency.equals(currency(payment))
                            && currency.equals(currency(invoice))
                            && currency.equals(paymentSource.currency())
                            && currency.equals(invoiceSource.currency())
                            && amount.equals(BigInteger.valueOf(paymentSource.minor()))
                            && amount.equals(BigInteger.valueOf(invoiceSource.minor()))
                            && amount.equals(money(payment, "amount_minor"))
                            && paymentSource.reference() == null
                            && nullableText(payment, "normalized_reference") == null
                            && (paymentSource.customerKey() == null
                                    || paymentSource
                                            .customerKey()
                                            .equals(invoiceSource.customerKey()))
                            && paymentSource.id().equals(text(candidate, "payment_id"))
                            && paymentSource.id().equals(text(payment, "record_id"))
                            && paymentSource.identifier().equals(text(payment, "normalized_id"))
                            && invoiceSource.id().equals(text(candidate, "invoice_id"))
                            && invoiceSource.id().equals(text(invoice, "invoice_id"))
                            && invoiceSource.customer().equals(text(invoice, "customer_id"))
                            && invoiceSource.date().toString().equals(text(invoice, "invoice_date"))
                            && paymentSource.date().toString().equals(text(payment, "event_date")));
            JsonNode originalPayment = jsonField(payment, "raw_record");
            require(
                    mapper.valueToTree(paymentSource.fields())
                                    .equals(originalPayment.path("fields"))
                            && originalPayment.path("extra_fields").isEmpty()
                            && Objects.equals(
                                    paymentSource.fields().get("invoice_reference"),
                                    nullableText(payment, "invoice_reference")));
            require(
                    "unmatched".equals(text(invoice, "status"))
                            && !sources.linkedInvoices().contains(invoiceSource.identifier())
                            && money(invoice, "confirmed_payment_minor").signum() == 0
                            && money(invoice, "linked_payment_minor").signum() == 0
                            && money(invoice, "overpayment_minor").signum() == 0
                            && nonnegative(invoice, "linked_payment_count") == 0
                            && amount.equals(money(invoice, "invoice_minor"))
                            && amount.equals(money(invoice, "outstanding_minor")));

            long distance =
                    Math.abs(ChronoUnit.DAYS.between(invoiceSource.date(), paymentSource.date()));
            require(
                    distance <= request.reviewWindowDays()
                            && distance == nonnegative(candidate, "date_distance_days")
                            && eligible.computeIfAbsent(paymentRow, ignored -> new HashSet<>())
                                    .add(invoiceRow));
            validated.add(
                    new CandidateEvidence(
                            paymentRow, invoiceRow, currency, paymentSource.minor(), candidate));
        }
        for (JsonNode candidate : candidates) {
            require(
                    nonnegative(candidate, "candidate_count")
                            == eligible.get(candidate.get("payment_source_row").longValue())
                                    .size());
        }
        for (var payment : payments.entrySet()) {
            String category = text(payment.getValue(), "category");
            int count = eligible.getOrDefault(payment.getKey(), Set.of()).size();
            require(
                    !CANDIDATE_CATEGORIES.contains(category)
                            || (category.equals("review_candidate") ? count == 1 : count > 1));
        }
        return validated;
    }

    private void validateAdvisory(
            List<JsonNode> advisory, Map<Long, JsonNode> payments, Map<Long, Set<Long>> eligible) {
        Map<Long, Set<Long>> ranks = new HashMap<>();
        for (JsonNode row : advisory) {
            long line = sourceRow(row, "payment_source_row");
            require(payments.containsKey(line));
            text(row, "status");
            text(row, "explanation");
            JsonNode rank = row.get("rank");
            require(rank != null);
            Set<Long> paymentRanks = ranks.computeIfAbsent(line, ignored -> new HashSet<>());
            if (rank.isNull()) {
                require(
                        paymentRanks.isEmpty()
                                && paymentRanks.add(0L)
                                && row.has("invoice_source_row")
                                && row.get("invoice_source_row").isNull());
            } else {
                long position = nonnegative(row, "rank");
                require(
                        position > 0
                                && position <= 8
                                && !paymentRanks.contains(0L)
                                && paymentRanks.add(position)
                                && eligible.getOrDefault(line, Set.of())
                                        .contains(sourceRow(row, "invoice_source_row")));
                require(jsonField(row, "evidence").isArray());
            }
        }
    }

    private JsonNode jsonField(JsonNode row, String field) {
        try {
            return mapper.readTree(text(row, field));
        } catch (JacksonException error) {
            throw ProcessingException.invalidResult();
        }
    }

    private static void validateArtifacts(List<Artifact> artifacts, boolean aiEnabled) {
        Set<String> expected = new HashSet<>(REPORTS);
        if (aiEnabled) {
            expected.add("ai_review.csv");
        }
        for (Artifact artifact : artifacts) {
            require(
                    artifact != null
                            && expected.remove(artifact.name())
                            && artifact.content() != null
                            && artifact.content().length > 0
                            && Fingerprints.sha256(artifact.content()).equals(artifact.sha256()));
        }
        require(expected.isEmpty());
    }

    private static Map<Long, JsonNode> keyed(List<JsonNode> rows, String sourceColumn) {
        Map<Long, JsonNode> indexed = new HashMap<>();
        for (JsonNode row : rows) {
            require(indexed.put(sourceRow(row, sourceColumn), row) == null);
        }
        return indexed;
    }

    private static String currency(JsonNode row) {
        String value = text(row, "currency");
        require(Set.of("CAD", "USD").contains(value));
        return value;
    }

    private static BigInteger money(JsonNode row, String field) {
        String value = text(row, field);
        require(INTEGER.matcher(value).matches());
        return new BigInteger(value);
    }

    private static BigInteger nullableMoney(JsonNode row, String field) {
        return nullableText(row, field) == null ? null : money(row, field);
    }

    private static String nullableText(JsonNode row, String field) {
        require(row != null && row.isObject() && row.has(field));
        return row.get(field).isNull() ? null : text(row, field);
    }

    private static String text(JsonNode row, String field) {
        require(row != null && row.isObject() && row.path(field).isTextual());
        return row.get(field).textValue();
    }

    private static long sourceRow(JsonNode row, String field) {
        long value = nonnegative(row, field);
        require(value >= 2);
        return value;
    }

    private static long nonnegative(JsonNode row, String field) {
        require(row != null && row.isObject());
        JsonNode value = row.path(field);
        require(
                value.isIntegralNumber()
                        && value.canConvertToLong()
                        && value.longValue() >= 0
                        && value.longValue() <= Integer.MAX_VALUE);
        return value.longValue();
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw ProcessingException.invalidResult();
        }
    }

    private record ControlKey(String kind, String currency) {}
}
