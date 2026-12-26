package io.reconcile.workspace.finance;

import com.ibm.icu.lang.UCharacter;
import io.reconcile.workspace.api.ApiException;
import io.reconcile.workspace.finance.FinanceModels.ImportIssue;
import io.reconcile.workspace.finance.FinanceModels.Kind;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;

final class SourceCsv {
    static final int MAX_BYTES = 2_097_152;
    private static final int MAX_RECORDS = 10_000;
    private static final int MAX_COLUMNS = 100;
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern AMOUNT = Pattern.compile("[+]?[0-9]+(?:\\.[0-9]{1,2})?");
    private static final Pattern SPACE =
            Pattern.compile(
                    "\\A[\\p{IsWhite_Space}\\x1c-\\x1f]+|[\\p{IsWhite_Space}\\x1c-\\x1f]+\\z");

    private SourceCsv() {}

    record Facts(String customer, String reference, LocalDate date, String currency, long total) {}

    record Row(int record, String sourceId, String identifier, Facts facts) {}

    record Parsed(
            List<String> headers,
            Map<String, String> mapping,
            List<Map<String, String>> sample,
            List<Row> rows,
            List<ImportIssue> issues,
            int records) {}

    static Parsed read(byte[] content, Kind kind, Map<String, String> requested) {
        if (content.length == 0 || content.length > MAX_BYTES) {
            throw ApiException.invalid("INVALID_CSV", "Upload a CSV between 1 byte and 2 MiB.");
        }
        try {
            String csv =
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
            if (csv.startsWith("\uFEFF")) csv = csv.substring(1);
            if (csv.indexOf('\0') >= 0) throw malformed();
            try (CSVParser parser = CSVParser.parse(csv, CSVFormat.DEFAULT)) {
                return parse(parser, kind, requested);
            }
        } catch (IOException | UncheckedIOException error) {
            throw malformed();
        }
    }

    private static Parsed parse(CSVParser parser, Kind kind, Map<String, String> requested) {
        var records = parser.iterator();
        if (!records.hasNext()) throw malformed();
        List<String> headers = Arrays.asList(records.next().values());
        if (headers.size() > MAX_COLUMNS
                || new HashSet<>(headers).size() != headers.size()
                || headers.stream().anyMatch(name -> name.isBlank() || name.length() > 200)) {
            throw ApiException.invalid(
                    "INVALID_HEADERS", "Use up to 100 unique, nonblank CSV headings.");
        }
        String id = kind + "_id";
        String date = kind + "_date";
        Set<String> required =
                kind == Kind.invoice
                        ? Set.of(id, date, "amount", "currency", "customer_id")
                        : Set.of(id, date, "amount", "currency");
        List<String> fields =
                new ArrayList<>(List.of(id, date, "amount", "currency", "customer_id"));
        if (kind == Kind.payment) fields.add("invoice_reference");
        if (!fields.containsAll(requested.keySet())) {
            throw ApiException.invalid(
                    "INVALID_MAPPING", "The mapping contains an unsupported field.");
        }
        Map<String, String> mapping = new LinkedHashMap<>();
        List<ImportIssue> issues = new ArrayList<>();
        for (String field : fields) {
            String heading = requested.getOrDefault(field, headers.contains(field) ? field : "");
            if (heading != null && headers.contains(heading) && !mapping.containsValue(heading)) {
                mapping.put(field, heading);
            } else if (required.contains(field) || (heading != null && !heading.isEmpty())) {
                issues.add(
                        new ImportIssue(
                                1,
                                "INVALID_MAPPING",
                                "Choose a distinct column for " + field + "."));
            }
        }
        List<Map<String, String>> sample = new ArrayList<>();
        List<Row> rows = new ArrayList<>();
        int count = 0;
        boolean mapped = issues.isEmpty();
        while (records.hasNext()) {
            var record = records.next();
            if (++count > MAX_RECORDS) {
                throw ApiException.invalid(
                        "TOO_MANY_RECORDS", "Split the CSV into batches of up to 10,000 records.");
            }
            Map<String, String> values = new LinkedHashMap<>();
            if (sample.size() < 5) {
                for (int index = 0; index < Math.min(record.size(), headers.size()); index++) {
                    String value = record.get(index);
                    values.put(
                            headers.get(index), value.substring(0, Math.min(value.length(), 240)));
                }
                sample.add(values);
            }
            if (!mapped) continue;
            try {
                if (record.size() != headers.size())
                    throw new IllegalArgumentException("Field count differs from the header.");
                Map<String, String> canonical = new LinkedHashMap<>();
                mapping.forEach(
                        (field, heading) ->
                                canonical.put(field, record.get(headers.indexOf(heading))));
                rows.add(row(count + 1, canonical, kind, id, date));
            } catch (IllegalArgumentException error) {
                issues.add(new ImportIssue(count + 1, "INVALID_RECORD", error.getMessage()));
            }
        }
        if (count == 0)
            issues.add(new ImportIssue(1, "EMPTY_IMPORT", "The CSV contains no data records."));
        return new Parsed(headers, mapping, sample, rows, issues, count);
    }

    private static Row row(
            int number, Map<String, String> values, Kind kind, String id, String date) {
        String sourceId = strip(values.get(id));
        if (sourceId.isEmpty() || sourceId.length() > 256) {
            throw new IllegalArgumentException(
                    "A stable source ID of up to 256 characters is required.");
        }
        String customer = key(values.get("customer_id"));
        String reference = key(values.get("invoice_reference"));
        if (kind == Kind.invoice && customer == null)
            throw new IllegalArgumentException("A customer ID is required for invoices.");
        if ((customer != null && customer.length() > 768)
                || (reference != null && reference.length() > 768)) {
            throw new IllegalArgumentException("Customer ID or invoice reference is too long.");
        }
        String currency = strip(values.get("currency")).toUpperCase(Locale.ROOT);
        if (!currency.equals("CAD") && !currency.equals("USD"))
            throw new IllegalArgumentException("Currency must be CAD or USD.");
        String amount = strip(values.get("amount"));
        long minor;
        try {
            if (!AMOUNT.matcher(amount).matches() || amount.length() > 22)
                throw new ArithmeticException();
            minor = new BigDecimal(amount).movePointRight(2).longValueExact();
            if (minor <= 0) throw new ArithmeticException();
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException(
                    "Use a positive amount with at most two decimal places in the supported range.");
        }
        LocalDate eventDate;
        String rawDate = strip(values.get(date));
        try {
            eventDate = LocalDate.parse(rawDate);
            if (!DATE.matcher(rawDate).matches() || eventDate.getYear() < 1)
                throw new IllegalArgumentException();
        } catch (DateTimeParseException | IllegalArgumentException error) {
            throw new IllegalArgumentException("Use a valid date in YYYY-MM-DD format.");
        }
        return new Row(
                number,
                sourceId,
                key(sourceId),
                new Facts(customer, reference, eventDate, currency, minor));
    }

    static String key(String value) {
        String cleaned = strip(value);
        return cleaned.isEmpty() ? null : UCharacter.foldCase(cleaned, true);
    }

    private static String strip(String value) {
        return value == null ? "" : SPACE.matcher(value).replaceAll("");
    }

    private static ApiException malformed() {
        return ApiException.invalid(
                "INVALID_CSV", "Use a well-formed UTF-8 CSV with a header row.");
    }
}
