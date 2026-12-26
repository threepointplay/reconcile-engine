package io.reconcile.workspace.finance;

import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.finance.FinanceModels.*;
import io.reconcile.workspace.finance.MatchingModels.RunCommand;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class DemoWorkspace {
    private static final UUID ID = UUID.fromString("1683c444-f29a-4610-9387-f245b82fee04");
    private static final String NAME = "Sample workspace";
    private static final String INVOICES =
            """
            invoice_id,customer_id,invoice_date,amount,currency
            INV-ONE,ONE,2026-01-01,100.00,CAD
            INV-SPLIT,SPLIT,2026-01-01,120.00,CAD
            INV-COMBO-A,COMBO,2026-01-01,35.00,CAD
            INV-COMBO-B,COMBO,2026-01-02,65.00,CAD
            INV-MANY-A,MANY,2026-01-01,70.00,CAD
            INV-MANY-B,MANY,2026-01-02,80.00,CAD
            INV-PARTIAL,PART,2026-01-01,100.00,CAD
            INV-OVER,OVER,2026-01-01,50.00,CAD
            INV-AMB-A,AMB,2026-01-01,45.00,CAD
            INV-AMB-B,AMB,2026-01-01,45.00,CAD
            INV-REVERSE,REV,2026-01-01,30.00,CAD
            INV-LATER,LATER,2026-01-01,55.00,USD
            """;
    private static final String PAYMENT_HEADER =
            "payment_id,customer_id,payment_date,amount,currency,invoice_reference\n";
    private static final String PAYMENTS =
            PAYMENT_HEADER
                    + """
            PAY-ONE,ONE,2026-01-03,100.00,CAD,INV-ONE
            PAY-SPLIT-A,SPLIT,2026-01-03,40.00,CAD,INV-SPLIT
            PAY-SPLIT-B,SPLIT,2026-01-04,80.00,CAD,INV-SPLIT
            PAY-COMBO,COMBO,2026-01-04,100.00,CAD,INV-COMBO-A;INV-COMBO-B
            PAY-MANY-A,MANY,2026-01-04,90.00,CAD,
            PAY-MANY-B,MANY,2026-01-04,60.00,CAD,
            PAY-PARTIAL,PART,2026-01-03,30.00,CAD,INV-PARTIAL
            PAY-OVER,OVER,2026-01-03,64.00,CAD,INV-OVER
            PAY-AMB,AMB,2026-01-03,45.00,CAD,
            PAY-REVERSE,REV,2026-01-03,30.00,CAD,INV-REVERSE
            """;
    private final FinanceStore store;
    private final WorkspaceImports imports;
    private final AllocationService allocations;
    private final WorkspaceMatching matching;
    private final boolean enabled;

    DemoWorkspace(
            FinanceStore store,
            WorkspaceImports imports,
            AllocationService allocations,
            WorkspaceMatching matching,
            @Value("${reconcile.demo-enabled:true}") boolean enabled) {
        this.store = store;
        this.imports = imports;
        this.allocations = allocations;
        this.matching = matching;
        this.enabled = enabled;
    }

    @Transactional
    public Workspace open() {
        if (!enabled) throw ApiException.missing("Sample workspace");
        int created =
                store.jdbc.update(
                        "INSERT INTO reconciliation_workspace (id, name) VALUES (?, ?) ON CONFLICT (id) DO NOTHING",
                        ID,
                        NAME);
        if (created == 0) return store.workspace(ID, false);
        upload(Kind.invoice, "demo-invoices.csv", INVOICES);
        upload(Kind.payment, "demo-payments.csv", PAYMENTS);
        matching.run(ID, new RunCommand(UUID.randomUUID(), 30, true));

        UUID p1 = source(Kind.payment, "PAY-MANY-A");
        UUID p2 = source(Kind.payment, "PAY-MANY-B");
        UUID i1 = source(Kind.invoice, "INV-MANY-A");
        UUID i2 = source(Kind.invoice, "INV-MANY-B");
        var lines =
                List.of(
                        new AllocationLine(p1, i1, "7000"),
                        new AllocationLine(p1, i2, "2000"),
                        new AllocationLine(p2, i2, "6000"));
        allocations.manual(
                ID,
                new AllocationCommand(
                        UUID.randomUUID(),
                        store.workspace(ID, false).revision(),
                        "demo-operator",
                        "Synthetic remittance specifies a shared split.",
                        lines));

        UUID reversed =
                store.jdbc.queryForObject(
                        "SELECT settlement_id FROM workspace_allocation WHERE workspace_id = ? AND payment_id = ?",
                        UUID.class,
                        ID,
                        source(Kind.payment, "PAY-REVERSE"));
        allocations.reverse(
                ID,
                reversed,
                new ReversalCommand(
                        UUID.randomUUID(),
                        "demo-operator",
                        "Payment reference was entered in error."));
        upload(Kind.invoice, "demo-invoices-repeat.csv", INVOICES);
        upload(
                Kind.payment,
                "demo-payments-follow-up.csv",
                PAYMENT_HEADER + "PAY-LATER,LATER,2026-01-11,55.00,USD,INV-LATER\n");
        matching.run(ID, new RunCommand(UUID.randomUUID(), 30, true));
        return store.workspace(ID, false);
    }

    private void upload(Kind kind, String filename, String data) {
        imports.importFile(
                ID,
                UUID.randomUUID(),
                kind,
                "demo-books",
                filename,
                data.getBytes(StandardCharsets.UTF_8),
                Map.of());
    }

    private UUID source(Kind kind, String sourceId) {
        return store.jdbc.queryForObject(
                "SELECT id FROM workspace_record WHERE workspace_id = ? AND kind = ? AND source_id = ?",
                UUID.class,
                ID,
                kind.name(),
                sourceId);
    }
}
