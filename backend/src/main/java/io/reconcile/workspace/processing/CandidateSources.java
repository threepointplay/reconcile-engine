package io.reconcile.workspace.processing;

import com.ibm.icu.lang.UCharacter;
import io.reconcile.workspace.processing.ProcessingContract.Request;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;

/** Reads just the submitted CSV facts needed to authorize an exact review settlement. */
record CandidateSources(
        Map<Long, Source> invoices, Map<Long, Source> payments, Set<String> linkedInvoices) {

    private static final CSVFormat CSV =
            CSVFormat.DEFAULT.builder().setIgnoreEmptyLines(false).get();
    private static final Pattern STRIP =
            Pattern.compile(
                    "\\A[\\p{IsWhite_Space}\\x1c-\\x1f]+|[\\p{IsWhite_Space}\\x1c-\\x1f]+\\z");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern AMOUNT = Pattern.compile("[+-]?[0-9]+(?:\\.[0-9]{1,2})?");

    /**
     * An invoice with any eligible explicit link is outside the exact review policy, even if a
     * processor response omits that link or reports no confirmed balance for an overpaid group.
     */
    static CandidateSources read(Request request) {
        var invoices = read(request.invoices().content(), "invoice");
        var payments = read(request.payments().content(), "payment");
        Map<String, Source> byIdentifier = new HashMap<>();
        invoices.values().forEach(invoice -> byIdentifier.put(invoice.identifier(), invoice));

        Set<String> linked = new HashSet<>();
        for (Source payment : payments.values()) {
            Source invoice = byIdentifier.get(payment.reference());
            if (invoice != null
                    && payment.currency().equals(invoice.currency())
                    && payment.customerMatches(invoice)) {
                linked.add(invoice.identifier());
            }
        }
        return new CandidateSources(invoices, payments, linked);
    }

    private static Map<Long, Source> read(byte[] bytes, String kind) {
        String idField = kind + "_id";
        String dateField = kind + "_date";
        boolean invoice = kind.equals("invoice");
        String required = invoice ? "customer_id" : "invoice_reference";
        Map<Long, Source> rows = new HashMap<>();
        Set<String> seen = new HashSet<>();
        Set<String> duplicates = new HashSet<>();

        try {
            String csv =
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (csv.startsWith("\uFEFF")) {
                csv = csv.substring(1);
            }
            if (csv.indexOf('\0') >= 0) {
                throw ProcessingException.invalidResult();
            }
            // Read the header as a record so quoted headers and multiline fields use the same
            // physical line numbering as Python, including BOMs, CRLFs and blank lines.
            try (CSVParser parser = CSVParser.parse(csv, CSV)) {
                var records = parser.iterator();
                if (!records.hasNext()) {
                    throw ProcessingException.invalidResult();
                }
                Map<String, Integer> header = new HashMap<>();
                var names = records.next().values();
                for (int column = 0; column < names.length; column++) {
                    String name = names[column];
                    if (strip(name).isEmpty() || header.put(name, column) != null) {
                        throw ProcessingException.invalidResult();
                    }
                }
                if (!header.keySet()
                        .containsAll(Set.of(idField, dateField, "amount", "currency", required))) {
                    throw ProcessingException.invalidResult();
                }

                int cursor = 0;
                long line = 1;
                while (records.hasNext()) {
                    var record = records.next();
                    int start = Math.toIntExact(record.getCharacterPosition());
                    while (cursor < start) {
                        char c = csv.charAt(cursor++);
                        if (c == '\r'
                                || (c == '\n' && (cursor == 1 || csv.charAt(cursor - 2) != '\r'))) {
                            line++;
                        }
                    }
                    int idColumn = header.get(idField);
                    String id = idColumn < record.size() ? record.get(idColumn) : "";
                    String identifier = identifier(id);
                    if (identifier != null && !seen.add(identifier)) {
                        duplicates.add(identifier);
                    }
                    if (identifier == null || record.size() != names.length) {
                        continue;
                    }
                    String customer =
                            header.containsKey("customer_id")
                                    ? record.get(header.get("customer_id"))
                                    : null;
                    String customerKey = identifier(customer);
                    String reference =
                            invoice ? null : identifier(record.get(header.get(required)));
                    String currency =
                            strip(record.get(header.get("currency"))).toUpperCase(Locale.ROOT);
                    if ((invoice && customerKey == null)
                            || !Set.of("CAD", "USD").contains(currency)) {
                        continue;
                    }
                    String date = strip(record.get(header.get(dateField)));
                    String amount = strip(record.get(header.get("amount")));
                    if (!DATE.matcher(date).matches() || !AMOUNT.matcher(amount).matches()) {
                        continue;
                    }
                    try {
                        LocalDate eventDate = LocalDate.parse(date);
                        long minor = new BigDecimal(amount).movePointRight(2).longValueExact();
                        if (eventDate.getYear() > 0 && minor > 0) {
                            Map<String, String> fields = new HashMap<>();
                            header.forEach((name, column) -> fields.put(name, record.get(column)));
                            rows.put(
                                    line,
                                    new Source(
                                            id,
                                            identifier,
                                            customer,
                                            customerKey,
                                            reference,
                                            eventDate,
                                            currency,
                                            minor,
                                            fields));
                        }
                    } catch (DateTimeParseException | ArithmeticException ignored) {
                        // Invalid source records cannot support an allocation.
                    }
                }
            }
        } catch (IOException | UncheckedIOException error) {
            throw ProcessingException.invalidResult();
        }
        // Any occurrence of a duplicate identifier disqualifies the group, even a malformed row.
        rows.values().removeIf(row -> duplicates.contains(row.identifier()));
        return rows;
    }

    private static String identifier(String value) {
        String stripped = value == null ? "" : strip(value);
        return stripped.isEmpty() ? null : UCharacter.foldCase(stripped, true);
    }

    private static String strip(String value) {
        return STRIP.matcher(value).replaceAll("");
    }

    record Source(
            String id,
            String identifier,
            String customer,
            String customerKey,
            String reference,
            LocalDate date,
            String currency,
            long minor,
            Map<String, String> fields) {

        boolean customerMatches(Source invoice) {
            return customerKey == null || customerKey.equals(invoice.customerKey());
        }
    }
}
