package io.reconcile.workspace.finance;

import static org.assertj.core.api.Assertions.assertThat;

import io.reconcile.workspace.finance.AllocationService.Edge;
import io.reconcile.workspace.finance.FinanceModels.Balance;
import io.reconcile.workspace.finance.FinanceModels.Kind;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class WorkspaceMatcherTest {
    @Test
    void workspaceLimitRetainsOpenEndpointsAndIndependentEvidenceWithoutSuggestions() {
        var records =
                List.of(
                        balance(Kind.payment, "pay", "a", 40, "inv"),
                        balance(Kind.invoice, "inv", "a", 40, null),
                        balance(Kind.payment, "other", "b", 60, null),
                        balance(Kind.payment, "bad", "b", 20, "inv"));
        var work = WorkspaceMatcher.current(records, Map.of(), Set.of(), 30, Map.of(), true);
        assertThat(work)
                .extracting(WorkspaceMatcher.ExceptionCase::category)
                .containsExactly("REFERENCE_CONTRADICTION", "UNASSESSED");
        assertThat(work.getLast().records())
                .containsExactlyInAnyOrderElementsOf(records.subList(0, 3));
        assertThat(work).allMatch(item -> item.proposals().isEmpty());
    }

    @Test
    void equalTotalsAreReviewedAcrossAllGroupedCardinalities() {
        var records =
                List.of(
                        balance(Kind.payment, "a1", "split", 34, null),
                        balance(Kind.payment, "a2", "split", 66, null),
                        balance(Kind.invoice, "a3", "split", 100, null),
                        balance(Kind.payment, "b1", "combined", 100, null),
                        balance(Kind.invoice, "b2", "combined", 39, null),
                        balance(Kind.invoice, "b3", "combined", 61, null),
                        balance(Kind.payment, "c1", "many", 60, null),
                        balance(Kind.payment, "c2", "many", 40, null),
                        balance(Kind.invoice, "c3", "many", 70, null),
                        balance(Kind.invoice, "c4", "many", 30, null));
        var report = WorkspaceMatcher.match(records, Map.of(), Set.of(), 30, true);
        assertThat(report.automatic()).isEmpty();
        assertThat(report.exceptions()).hasSize(3);
        var proposals =
                report.exceptions().stream().flatMap(item -> item.proposals().stream()).toList();
        assertThat(proposals)
                .extracting(proposal -> proposal.edges().size())
                .containsExactlyInAnyOrder(2, 2, 3, 3);
        assertThat(report.exceptions())
                .extracting(WorkspaceMatcher.ExceptionCase::category)
                .contains("AMBIGUOUS_GROUP");
    }

    @Test
    void incompleteReferencesReserveKnownTargetsAndCompetitionAbstains() {
        var records =
                List.of(
                        balance(Kind.payment, "incomplete", "c1", 10, "target;missing"),
                        balance(Kind.payment, "weaker", "c1", 10, null),
                        balance(Kind.invoice, "target", "c1", 10, null),
                        balance(Kind.invoice, "contested", "c2", 10, null),
                        balance(Kind.payment, "claim-1", "c2", 6, "contested"),
                        balance(Kind.payment, "claim-2", "c2", 6, "contested"));
        var report = WorkspaceMatcher.match(records, Map.of(), Set.of(), 30, true);
        assertThat(report.automatic()).isEmpty();
        assertThat(report.exceptions())
                .extracting(WorkspaceMatcher.ExceptionCase::category)
                .containsExactlyInAnyOrder(
                        "REFERENCE_UNRESOLVED",
                        "NO_CANDIDATES",
                        "COMPETING_REFERENCES",
                        "COMPETING_REFERENCES");
    }

    @Test
    void boundedSearchAbstainsForDensePartitions() {
        List<Balance> records = new ArrayList<>();
        records.add(balance(Kind.payment, "payment", "same", 100, null));
        for (int index = 0; index <= WorkspaceMatcher.PARTITION_LIMIT; index++) {
            records.add(balance(Kind.invoice, "invoice-" + index, "same", 100, null));
        }
        var report = WorkspaceMatcher.match(records, Map.of(), Set.of(), 30, true);
        assertThat(report.exceptions())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.category()).isEqualTo("SEARCH_LIMIT");
                            assertThat(item.proposals()).isEmpty();
                        });
    }

    @Test
    void randomizedPlansNeverAllocateMoreThanEitherEndpoint() {
        Random random = new Random(17L);
        for (int run = 0; run < 100; run++) {
            List<Balance> records = new ArrayList<>();
            for (int pair = 0; pair < 20; pair++) {
                String invoice = "i" + pair;
                String customer = "c" + pair;
                long due = random.nextLong(1, Long.MAX_VALUE);
                records.add(balance(Kind.invoice, invoice, customer, due, null));
                records.add(
                        balance(
                                Kind.payment,
                                "p" + pair,
                                customer,
                                random.nextLong(1, Long.MAX_VALUE),
                                invoice));
                if (random.nextBoolean()) {
                    records.add(
                            balance(
                                    Kind.payment,
                                    "second" + pair,
                                    customer,
                                    random.nextLong(1, Long.MAX_VALUE),
                                    invoice));
                }
            }
            Map<UUID, Balance> balances =
                    records.stream().collect(Collectors.toMap(Balance::id, Function.identity()));
            var result = WorkspaceMatcher.match(records, Map.of(), Set.of(), 30, true);
            Map<UUID, Long> consumed = new HashMap<>();
            for (Edge edge :
                    result.automatic().stream()
                            .flatMap(proposal -> proposal.edges().stream())
                            .toList()) {
                assertThat(edge.amount()).isPositive();
                assertThat(balances.get(edge.invoice()).customer())
                        .isEqualTo(balances.get(edge.payment()).customer());
                consumed.merge(edge.payment(), edge.amount(), Math::addExact);
                consumed.merge(edge.invoice(), edge.amount(), Math::addExact);
            }
            consumed.forEach(
                    (id, amount) ->
                            assertThat(amount).isLessThanOrEqualTo(balances.get(id).available()));
        }
    }

    private static Balance balance(
            Kind kind, String id, String customer, long amount, String reference) {
        return new Balance(
                UUID.randomUUID(),
                kind,
                "books",
                id,
                customer,
                reference,
                LocalDate.of(2026, 1, kind == Kind.invoice ? 1 : 2),
                "CAD",
                Long.toString(amount),
                Long.toString(amount),
                kind == Kind.invoice ? "OUTSTANDING" : "UNAPPLIED",
                UUID.randomUUID(),
                2);
    }
}
