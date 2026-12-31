package io.reconcile.workspace.finance;

import io.reconcile.workspace.finance.AllocationService.Edge;
import io.reconcile.workspace.finance.FinanceModels.AllocationLine;
import io.reconcile.workspace.finance.FinanceModels.Balance;
import io.reconcile.workspace.finance.FinanceModels.Kind;
import java.math.BigInteger;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic candidate generation. Only eligible, non-competing explicit references may
 * auto-post.
 */
final class WorkspaceMatcher {
    static final int PARTITION_LIMIT = 10;
    private static final int MAX_SUBSET = 3;
    private static final int MAX_ALTERNATIVES = 8;
    private static final int MAX_COMPARISONS = 1_000;
    private static final int MAX_AUTOMATIC_GROUPS = 500;
    private static final long BUDGET_NANOS = Duration.ofSeconds(2).toNanos();
    private static final Comparator<Balance> ORDER =
            Comparator.comparing(Balance::date)
                    .thenComparing(Balance::sourceId)
                    .thenComparing(Balance::id);

    record Proposal(String evidence, List<Edge> edges) {
        List<AllocationLine> lines() {
            return edges.stream()
                    .map(
                            edge ->
                                    new AllocationLine(
                                            edge.payment(),
                                            edge.invoice(),
                                            Long.toString(edge.amount())))
                    .toList();
        }
    }

    record ExceptionCase(
            String category, String message, List<Balance> records, List<Proposal> proposals) {}

    record Result(List<Proposal> automatic, List<ExceptionCase> exceptions) {}

    private record ReferenceKey(String namespace, String identifier) {}

    private record References(List<Balance> targets, boolean resolved) {}

    private record PartitionKey(String namespace, String currency, String customer) {}

    private record Partition(List<Balance> payments, List<Balance> invoices, boolean current) {
        Partition(boolean current) {
            this(new ArrayList<>(), new ArrayList<>(), current);
        }

        List<Balance> records() {
            List<Balance> result = new ArrayList<>(payments);
            result.addAll(invoices);
            return current ? result : result.stream().limit(40).toList();
        }
    }

    private record Subset(List<Balance> records, BigInteger total) {}

    private WorkspaceMatcher() {}

    static Result match(
            List<Balance> records,
            Map<UUID, String> allocatedCustomers,
            Set<UUID> reviewOnlyPayments,
            int window,
            boolean autoReferences) {
        return evaluate(
                records,
                allocatedCustomers,
                reviewOnlyPayments,
                window,
                autoReferences,
                null,
                false);
    }

    // A read has access to closed records as well. They can establish evidence but cannot
    // reserve open invoices, enter candidate search or cause a posting.
    static List<ExceptionCase> current(
            List<Balance> records,
            Map<UUID, String> customers,
            Set<UUID> reviewOnly,
            int window,
            Map<UUID, Set<UUID>> applied,
            boolean limited) {
        return evaluate(records, customers, reviewOnly, window, false, applied, limited)
                .exceptions();
    }

    private static Result evaluate(
            List<Balance> records,
            Map<UUID, String> allocatedCustomers,
            Set<UUID> reviewOnlyPayments,
            int window,
            boolean autoReferences,
            Map<UUID, Set<UUID>> applied,
            boolean limited) {
        boolean current = applied != null;
        long started = System.nanoTime();
        List<Balance> sorted = records.stream().sorted(ORDER).toList();
        Map<ReferenceKey, Balance> invoicesByReference = new HashMap<>();
        for (Balance record : sorted) {
            if (record.kind() == Kind.invoice) {
                invoicesByReference.put(
                        new ReferenceKey(
                                record.sourceNamespace(), SourceCsv.key(record.sourceId())),
                        record);
            }
        }
        List<Proposal> automatic = new ArrayList<>();
        List<ExceptionCase> exceptions = new ArrayList<>();
        Set<UUID> protectedRecords = new HashSet<>();
        Map<Balance, Proposal> explicit = new LinkedHashMap<>();
        Map<UUID, BigInteger> claims = new HashMap<>();
        for (Balance payment : sorted) {
            if (payment.kind() != Kind.payment) continue;
            boolean closed = payment.available() == 0;
            if (closed && !current) continue;
            if (payment.reference() == null) {
                if (current && payment.customer() == null) {
                    exceptions.add(
                            exception(
                                    "MISSING_EVIDENCE",
                                    "The source has neither a customer nor an invoice reference. Verify the remittance.",
                                    payment,
                                    List.of()));
                    protectedRecords.add(payment.id());
                }
                continue;
            }
            protectedRecords.add(payment.id());
            References references = referenceTargets(payment, invoicesByReference);
            List<Balance> targets = references.targets();
            if (!closed) targets.forEach(invoice -> protectedRecords.add(invoice.id()));
            String customer = allocatedCustomers.getOrDefault(payment.id(), payment.customer());
            if (!references.resolved()) {
                exceptions.add(
                        exception(
                                "REFERENCE_UNRESOLVED",
                                "One or more named invoices are settled, missing or ambiguous in this source namespace.",
                                payment,
                                targets));
                continue;
            }
            if (targets.stream()
                            .anyMatch(
                                    invoice ->
                                            !payment.currency().equals(invoice.currency())
                                                    || (customer != null
                                                            && !customer.equals(
                                                                    invoice.customer())))
                    || targets.stream().map(Balance::customer).distinct().count() > 1) {
                exceptions.add(
                        exception(
                                "REFERENCE_CONTRADICTION",
                                "A named invoice has a contradictory currency or customer identity.",
                                payment,
                                targets));
                continue;
            }
            if (closed) continue;
            if (current
                    && targets.stream()
                            .allMatch(
                                    invoice ->
                                            invoice.available() == 0
                                                    && applied.getOrDefault(payment.id(), Set.of())
                                                            .contains(invoice.id()))) {
                exceptions.add(
                        exception(
                                "UNAPPLIED_OVERPAYMENT",
                                "The named invoices are settled. Check how to handle the remaining payment.",
                                payment,
                                targets));
                continue;
            }
            if (limited) {
                protectedRecords.remove(payment.id());
                continue;
            }
            if (targets.stream()
                    .anyMatch(
                            invoice ->
                                    !withinWindow(payment, invoice, window)
                                            || invoice.available() == 0)) {
                exceptions.add(
                        exception(
                                "REFERENCE_UNAVAILABLE",
                                "A named invoice is settled or falls outside the selected date window.",
                                payment,
                                targets));
                continue;
            }
            List<Edge> edges;
            if (targets.size() == 1) {
                Balance invoice = targets.getFirst();
                edges =
                        List.of(
                                new Edge(
                                        payment.id(),
                                        invoice.id(),
                                        Math.min(payment.available(), invoice.available())));
            } else if (total(targets).equals(BigInteger.valueOf(payment.available()))) {
                edges =
                        targets.stream()
                                .map(
                                        invoice ->
                                                new Edge(
                                                        payment.id(),
                                                        invoice.id(),
                                                        invoice.available()))
                                .toList();
            } else {
                exceptions.add(
                        exception(
                                "REFERENCE_SPLIT_UNCERTAIN",
                                "Several invoices are named and the payment does not equal their outstanding total. Use remittance evidence to enter the split.",
                                payment,
                                targets));
                continue;
            }
            for (Edge edge : edges)
                claims.merge(edge.invoice(), BigInteger.valueOf(edge.amount()), BigInteger::add);
            explicit.put(
                    payment,
                    new Proposal("Explicit invoice reference in the same source namespace", edges));
        }
        if (limited) {
            Map<String, List<Balance>> unassessed = new LinkedHashMap<>();
            for (Balance record : sorted) {
                if (record.available() > 0
                        && (record.kind() == Kind.invoice
                                || !protectedRecords.contains(record.id()))) {
                    unassessed
                            .computeIfAbsent(record.currency(), unused -> new ArrayList<>())
                            .add(record);
                }
            }
            unassessed
                    .values()
                    .forEach(
                            group ->
                                    exceptions.add(
                                            new ExceptionCase(
                                                    "UNASSESSED",
                                                    "Too many open records for candidate search. Check balances manually.",
                                                    group,
                                                    List.of())));
            return new Result(List.of(), exceptions);
        }
        Map<UUID, Balance> invoiceById = new HashMap<>();
        invoicesByReference.values().forEach(invoice -> invoiceById.put(invoice.id(), invoice));
        explicit.forEach(
                (payment, proposal) -> {
                    List<Balance> targets =
                            proposal.edges().stream()
                                    .map(edge -> invoiceById.get(edge.invoice()))
                                    .toList();
                    boolean competing =
                            targets.stream()
                                    .anyMatch(
                                            invoice ->
                                                    claims.get(invoice.id())
                                                                    .compareTo(
                                                                            BigInteger.valueOf(
                                                                                    invoice
                                                                                            .available()))
                                                            > 0);
                    if (autoReferences
                            && !competing
                            && !reviewOnlyPayments.contains(payment.id())
                            && automatic.size() < MAX_AUTOMATIC_GROUPS) {
                        automatic.add(proposal);
                    } else {
                        String message =
                                competing
                                        ? "Competing referenced payments exceed the available invoice balance."
                                        : reviewOnlyPayments.contains(payment.id())
                                                ? "A prior rejection or reversal affects this payment. Verify the remittance before reposting."
                                                : "Review the explicit reference and confirm the proposed allocation.";
                        exceptions.add(
                                new ExceptionCase(
                                        competing ? "COMPETING_REFERENCES" : "REFERENCE_REVIEW",
                                        message,
                                        related(payment, targets),
                                        List.of(proposal)));
                    }
                });

        Map<PartitionKey, Partition> partitions = new LinkedHashMap<>();
        for (Balance record : sorted) {
            if (record.available() == 0 || protectedRecords.contains(record.id())) continue;
            String customer = allocatedCustomers.getOrDefault(record.id(), record.customer());
            if (customer == null) {
                exceptions.add(
                        exception(
                                "MISSING_EVIDENCE",
                                "No explicit invoice reference or identified customer is available.",
                                record,
                                List.of()));
                continue;
            }
            var key = new PartitionKey(record.sourceNamespace(), record.currency(), customer);
            Partition partition = partitions.computeIfAbsent(key, unused -> new Partition(current));
            (record.kind() == Kind.payment ? partition.payments() : partition.invoices())
                    .add(record);
        }
        for (Partition partition : partitions.values()) {
            if (partition.payments().isEmpty()) continue;
            if (partition.invoices().isEmpty()) {
                exceptions.add(
                        new ExceptionCase(
                                "NO_CANDIDATES",
                                "No open invoice shares this source namespace, customer and currency.",
                                partition.records(),
                                List.of()));
            } else if (partition.payments().size() > PARTITION_LIMIT
                    || partition.invoices().size() > PARTITION_LIMIT
                    || System.nanoTime() - started > BUDGET_NANOS) {
                exceptions.add(limited(partition));
            } else {
                exceptions.add(candidates(partition, window, started));
            }
        }
        return new Result(automatic, exceptions);
    }

    private static ExceptionCase candidates(Partition partition, int window, long started) {
        Map<BigInteger, List<Subset>> invoices = new HashMap<>();
        for (Subset subset : subsets(partition.invoices())) {
            invoices.computeIfAbsent(subset.total(), unused -> new ArrayList<>()).add(subset);
        }
        Map<List<Edge>, Proposal> alternatives = new LinkedHashMap<>();
        int comparisons = 0;
        for (Subset payments : subsets(partition.payments())) {
            for (Subset group : invoices.getOrDefault(payments.total(), List.of())) {
                if (++comparisons > MAX_COMPARISONS || System.nanoTime() - started > BUDGET_NANOS)
                    return limited(partition);
                List<Balance> openInvoices = group.records();
                addAlternative(alternatives, payments.records(), openInvoices, window);
                if (payments.records().size() > 1 && openInvoices.size() > 1) {
                    addAlternative(
                            alternatives, payments.records(), openInvoices.reversed(), window);
                }
                if (alternatives.size() > MAX_ALTERNATIVES) return limited(partition);
            }
        }
        if (alternatives.isEmpty()
                && partition.payments().size() == 1
                && partition.invoices().size() == 1) {
            Balance payment = partition.payments().getFirst();
            Balance invoice = partition.invoices().getFirst();
            if (withinWindow(payment, invoice, window)) {
                List<Edge> edge =
                        List.of(
                                new Edge(
                                        payment.id(),
                                        invoice.id(),
                                        Math.min(payment.available(), invoice.available())));
                alternatives.put(
                        edge,
                        new Proposal(
                                "Partial amount with the same customer, currency and date window",
                                edge));
            }
        }
        var ranked =
                alternatives.values().stream()
                        .sorted(Comparator.comparingInt(p -> p.edges().size()))
                        .toList();
        String category =
                ranked.isEmpty()
                        ? "NO_CANDIDATES"
                        : ranked.size() == 1 ? "REVIEW_CANDIDATE" : "AMBIGUOUS_GROUP";
        String message =
                ranked.isEmpty()
                        ? "No supported allocation fits the evidence and date window."
                        : ranked.size() == 1
                                ? "Verify the association with remittance evidence before confirming."
                                : "Compare the feasible alternatives and verify the intended allocation with remittance evidence.";
        return new ExceptionCase(category, message, partition.records(), ranked);
    }

    private static void addAlternative(
            Map<List<Edge>, Proposal> output,
            List<Balance> payments,
            List<Balance> invoices,
            int window) {
        List<Edge> edges = new ArrayList<>();
        int paymentIndex = 0;
        int invoiceIndex = 0;
        long paymentLeft = payments.getFirst().available();
        long invoiceLeft = invoices.getFirst().available();
        while (paymentIndex < payments.size() && invoiceIndex < invoices.size()) {
            Balance payment = payments.get(paymentIndex);
            Balance invoice = invoices.get(invoiceIndex);
            if (!withinWindow(payment, invoice, window)) return;
            long amount = Math.min(paymentLeft, invoiceLeft);
            edges.add(new Edge(payment.id(), invoice.id(), amount));
            paymentLeft -= amount;
            invoiceLeft -= amount;
            if (paymentLeft == 0 && ++paymentIndex < payments.size())
                paymentLeft = payments.get(paymentIndex).available();
            if (invoiceLeft == 0 && ++invoiceIndex < invoices.size())
                invoiceLeft = invoices.get(invoiceIndex).available();
        }
        String evidence =
                payments.size() == 1 && invoices.size() == 1
                        ? "Exact available amount with the same customer, currency and date window"
                        : "Equal group totals with the same customer, currency and compatible dates";
        List<Edge> canonical =
                edges.stream()
                        .sorted(Comparator.comparing(Edge::payment).thenComparing(Edge::invoice))
                        .toList();
        output.putIfAbsent(canonical, new Proposal(evidence, canonical));
    }

    private static List<Subset> subsets(List<Balance> records) {
        List<Subset> result = new ArrayList<>();
        for (int size = 1; size <= MAX_SUBSET; size++)
            collect(records, 0, size, new ArrayList<>(), BigInteger.ZERO, result);
        return result;
    }

    private static void collect(
            List<Balance> records,
            int start,
            int remaining,
            List<Balance> selected,
            BigInteger sum,
            List<Subset> result) {
        if (remaining == 0) {
            result.add(new Subset(List.copyOf(selected), sum));
            return;
        }
        for (int index = start; index <= records.size() - remaining; index++) {
            Balance record = records.get(index);
            selected.add(record);
            collect(
                    records,
                    index + 1,
                    remaining - 1,
                    selected,
                    sum.add(BigInteger.valueOf(record.available())),
                    result);
            selected.removeLast();
        }
    }

    private static BigInteger total(List<Balance> balances) {
        return balances.stream()
                .map(record -> BigInteger.valueOf(record.available()))
                .reduce(BigInteger.ZERO, BigInteger::add);
    }

    private static References referenceTargets(
            Balance payment, Map<ReferenceKey, Balance> invoices) {
        Balance exact =
                invoices.get(new ReferenceKey(payment.sourceNamespace(), payment.reference()));
        if (exact != null) return new References(List.of(exact), true);
        String[] names = payment.reference().split(";", -1);
        if (names.length > 8) return new References(List.of(), false);
        Set<Balance> targets = new LinkedHashSet<>();
        for (String name : names) {
            Balance invoice =
                    invoices.get(new ReferenceKey(payment.sourceNamespace(), SourceCsv.key(name)));
            if (invoice != null) targets.add(invoice);
        }
        return new References(List.copyOf(targets), targets.size() == names.length);
    }

    private static boolean withinWindow(Balance payment, Balance invoice, int window) {
        long days = ChronoUnit.DAYS.between(invoice.date(), payment.date());
        return days >= 0 && days <= window;
    }

    private static ExceptionCase exception(
            String code, String message, Balance record, List<Balance> others) {
        return new ExceptionCase(code, message, related(record, others), List.of());
    }

    private static List<Balance> related(Balance record, List<Balance> others) {
        List<Balance> records = new ArrayList<>();
        records.add(record);
        records.addAll(others);
        return records;
    }

    private static ExceptionCase limited(Partition partition) {
        return new ExceptionCase(
                "SEARCH_LIMIT",
                "Candidate search reached a workspace limit. Inspect the open balances and use source evidence for manual allocation.",
                partition.records(),
                List.of());
    }
}
