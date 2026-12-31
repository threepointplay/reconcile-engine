package io.reconcile.workspace.finance;

import io.reconcile.workspace.finance.FinanceModels.*;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.commons.csv.*;
import org.springframework.http.ContentDisposition;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v4/workspaces/{workspace}/reports")
class SpreadsheetReports {
    private final FinanceStore store;
    private final CurrentWork current;
    private static final int SIZE = 100;
    private static final Pattern FORMULA = Pattern.compile("^[\\p{Z}\\p{Cc}\\p{Cf}]*[=+@\\-＝＋－＠]");

    SpreadsheetReports(FinanceStore store, CurrentWork current) {
        this.store = store;
        this.current = current;
    }

    enum Report {
        invoices,
        payments,
        allocations,
        work,
        summary
    }

    @GetMapping("/{report}.csv")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public void download(
            @PathVariable UUID workspace, @PathVariable Report report, HttpServletResponse response)
            throws IOException {
        String name = store.workspace(workspace, false).name().replaceAll("[^\\p{L}\\p{N}-]+", "-");
        String filename = "Clerklet-" + name + "-" + report + "-" + LocalDate.now() + ".csv";
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader(
                "Content-Disposition",
                ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.UTF_8)
                        .build()
                        .toString());
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        var out =
                new BufferedWriter(
                        new OutputStreamWriter(response.getOutputStream(), StandardCharsets.UTF_8));
        out.write('\ufeff');
        var csv =
                new CSVPrinter(out, CSVFormat.RFC4180.builder().setQuoteMode(QuoteMode.ALL).get());
        switch (report) {
            case invoices, payments ->
                    balances(
                            csv,
                            workspace,
                            report == Report.invoices ? Kind.invoice : Kind.payment);
            case allocations -> allocations(csv, workspace);
            case work -> work(csv, current.read(workspace));
            case summary -> summary(csv, current.read(workspace));
        }
        csv.flush();
    }

    private void balances(CSVPrinter csv, UUID workspace, Kind kind) throws IOException {
        row(
                csv,
                kind == Kind.invoice ? "Invoice number" : "Payment ID",
                "Source",
                "Customer",
                "Date",
                "Invoice reference",
                "Currency",
                "Original",
                "Allocated",
                "Remaining",
                "Status");
        for (int page = 0; ; page++) {
            var records = store.records(workspace, kind, "", "", page, SIZE);
            for (var r : records.items()) {
                row(
                        csv,
                        r.sourceId(),
                        r.sourceNamespace(),
                        r.customer(),
                        r.date(),
                        r.reference(),
                        r.currency(),
                        money(r.totalMinor()),
                        money(r.appliedMinor()),
                        money(r.remainingMinor()),
                        r.status());
            }
            if ((page + 1L) * SIZE >= records.total()) break;
        }
    }

    private void allocations(CSVPrinter csv, UUID workspace) throws IOException {
        row(
                csv,
                "Recorded (UTC)",
                "Action",
                "Group",
                "Reverses group",
                "Payment ID",
                "Payment source",
                "Invoice number",
                "Invoice source",
                "Customer",
                "Currency",
                "Applied change",
                "Operator",
                "Reason");
        for (int page = 0; ; page++) {
            var groups = store.settlements(workspace, null, page, SIZE);
            Set<UUID> ids = new HashSet<>();
            for (var group : groups.items())
                for (var line : group.lines()) {
                    ids.add(line.paymentId());
                    ids.add(line.invoiceId());
                }
            Map<UUID, Balance> records = new HashMap<>();
            for (var r : store.balances(workspace, ids.toArray(UUID[]::new)))
                records.put(r.id(), r);
            for (var group : groups.items()) {
                for (var line : group.lines()) {
                    var payment = records.get(line.paymentId());
                    var invoice = records.get(line.invoiceId());
                    var amount = money(line.amountMinor());
                    row(
                            csv,
                            group.createdAt(),
                            group.type(),
                            group.id(),
                            group.reversesId(),
                            payment.sourceId(),
                            payment.sourceNamespace(),
                            invoice.sourceId(),
                            invoice.sourceNamespace(),
                            invoice.customer(),
                            line.currency(),
                            group.reversesId() == null ? amount : amount.negate(),
                            group.actor(),
                            group.reason());
                }
            }
            if ((page + 1L) * SIZE >= groups.total()) break;
        }
    }

    private void work(CSVPrinter csv, CurrentWork.Snapshot snapshot) throws IOException {
        row(
                csv,
                "As of (UTC)",
                "Group",
                "Status",
                "Reason",
                "Record type",
                "Source",
                "Reference",
                "Customer",
                "Date",
                "Currency",
                "Remaining");
        int number = 0;
        for (var item : snapshot.conditions()) {
            number++;
            if (item.related().isEmpty())
                row(
                        csv,
                        snapshot.asOf(),
                        number,
                        item.status(),
                        item.message(),
                        "",
                        "",
                        "",
                        "",
                        "",
                        "",
                        "");
            for (var r : item.related())
                row(
                        csv,
                        snapshot.asOf(),
                        number,
                        item.status(),
                        item.message(),
                        r.kind(),
                        r.sourceNamespace(),
                        r.sourceId(),
                        r.customer(),
                        r.date(),
                        r.currency(),
                        money(r.remainingMinor()));
        }
    }

    private void summary(CSVPrinter csv, CurrentWork.Snapshot snapshot) throws IOException {
        row(
                csv,
                "As of (UTC)",
                "Currency",
                "Invoiced",
                "Outstanding",
                "Received",
                "Allocated",
                "Unapplied",
                "Totals valid",
                "Actionable groups",
                "Blocked groups",
                "Unassessed groups",
                "Assessment",
                "Last match coverage");
        for (var progress : snapshot.progress()) {
            var c = progress.control();
            var count = progress.counts();
            row(
                    csv,
                    snapshot.asOf(),
                    c.currency(),
                    money(c.invoiceTotal()),
                    money(c.outstanding()),
                    money(c.paymentTotal()),
                    money(c.allocated()),
                    money(c.unapplied()),
                    c.valid(),
                    count.actionable(),
                    count.blocked(),
                    count.unassessed(),
                    snapshot.assessment(),
                    snapshot.runCoverage());
        }
    }

    private static BigDecimal money(String minor) {
        return new BigDecimal(minor).movePointLeft(2);
    }

    // CSV quoting protects field boundaries. Text also needs protection after a spreadsheet removes
    // quotes.
    private static void row(CSVPrinter csv, Object... fields) throws IOException {
        for (Object field : fields) {
            if (field instanceof String text && FORMULA.matcher(text).find()) csv.print("'" + text);
            else csv.print(field);
        }
        csv.println();
    }
}
