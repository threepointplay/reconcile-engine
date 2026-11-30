# Reconcile Engine

Reconcile Engine compares invoice and payment exports from separate systems. It uses DuckDB SQL to confirm payments with reliable invoice references, calculate settlement balances, and route exceptions for review. Every decision can be traced to the original CSV line, and exact per-currency controls verify that accepted payment amounts are fully accounted for.

**Stack** · Python 3.12+ · DuckDB SQL · Typer · Jinja2 · pytest · Ruff · mypy · GitHub Actions

## Try it

From the repository root with Python 3.12 or later, create and activate a virtual environment.

```sh
python -m venv .venv
source .venv/bin/activate
```

On Windows PowerShell, activate with `.\.venv\Scripts\Activate.ps1`.

```sh
python -m pip install .
reconcile run --invoices examples/invoices.csv --payments examples/payments.csv --output reports/demo
```

Open `reports/demo/report.html` in a browser. The synthetic examples import 18 invoice rows and 23 payment rows. They yield **5 confirmed payment links**, **3 fully settled invoices**, **1 partial invoice**, and **1 overpaid group**. The demo also exercises missing and invalid references, cross-currency references, duplicate exports, normalization collisions, and rejected amounts. [Invoice input](examples/invoices.csv) · [Payment input](examples/payments.csv)

![Generated report showing settlement counts, currency controls, and source lines](examples/report-preview.png)

The CLI accepts `--review-window-days N` (default 7, with 0 for same-day candidates). Use `reconcile run --help` for all options. Exit code 0 means the reports were generated and the integrity checks passed, including when business exceptions exist. Exit code 1 indicates a fatal import, processing, integrity, or report-write error. Typer uses exit code 2 for invalid arguments.

## Input schema

| File | Required columns | Optional columns |
| --- | --- | --- |
| Invoices | `invoice_id`, `customer_id`, `invoice_date`, `amount`, `currency` | Extra columns retained in exception payloads |
| Payments | `payment_id`, `invoice_reference`, `payment_date`, `amount`, `currency` | `customer_id`, `description`, and extra columns |

Headers are case-sensitive and can appear in any order. Both files use UTF-8, with an optional BOM, comma separators, and `YYYY-MM-DD` dates. Invoice and payment IDs are required, invoice customer IDs are required, and a blank payment reference represents a missing reference. A header-only file is an empty batch. A missing, unreadable, or structurally malformed CSV is a fatal input error. Recoverable row-width errors and field validation failures retain the original fields in the exceptions report. Source row numbers are 1-based physical lines, measured at the start of each record, including quoted multiline records.

The engine accepts positive CAD and USD amounts written as plain decimal numbers with at most two fractional digits. Python parses them with `Decimal` and converts them exactly to integer minor units. A record can contain up to 9,223,372,036,854,775,807 minor units. DuckDB widens aggregate sums to `HUGEINT`. Excess precision, zero, negative values, unsupported currencies, and out-of-range amounts are quarantined.

## Matching policy

| Evidence or outcome | Decision |
| --- | --- |
| Unique valid normalized reference, same currency, one payment covers the invoice | Confirm the payment as an exact reference match. |
| One or more eligible payments total less than the invoice | Confirm those links, mark the invoice partial, and report the remaining balance. |
| Multiple distinct eligible payments total the invoice amount | Confirm all contributing links as a split settlement. |
| Eligible payments total more than the invoice | Report the linked total and excess. Every payment in the group stays unresolved and the invoice balance is pending review. |
| Repeated invoice or payment ID | Quarantine the entire group, including rows that fail validation. Identical payloads, differing payloads, and normalization collisions have distinct categories. |
| Blank payment reference | Suggest still-unmatched invoices with the same currency and exact amount, within the absolute date window. Require the same normalized customer if the payment supplies one. The payment remains unresolved with zero, one, or multiple candidates. |
| Unknown, duplicate, invalid, or cross-currency target | Report the specific reference exception. |

Identifiers, references, and customer IDs use outer-whitespace trimming and Unicode case folding. Punctuation, internal whitespace, and leading zeros are preserved. When different original IDs map to the same key, all rows in the group are ambiguous even if their amounts agree. Duplicate payload comparison uses the parsed source fields, including extra columns. Payments with distinct IDs may legitimately carry identical amounts.

## Reports and financial controls

| Output | Contents |
| --- | --- |
| `summary.csv` | Imported and accepted counts, invoice and payment outcomes, duplicate groups, and ambiguity counts |
| `control_totals.csv` | Counts and amounts by source type and currency, including raw, accepted, invalid, duplicate, confirmed, and unresolved totals |
| `matches.csv` | Each confirmed invoice-payment link, original IDs and reference, amounts, rule, and both sources |
| `invoice_status.csv` | Every accepted invoice, linked and confirmed totals, outstanding balance or excess, and source |
| `exceptions.csv` | Unresolved payments, non-settled invoices, and quarantined rows with reason, provenance, and raw fields |
| `review_candidates.csv` | Review-only payment/invoice pairs with date distance, candidate count, and both sources |
| `report.html` | Standalone, escaped HTML with controls, exception categories, and traceable samples |

CSV monetary columns ending in `_minor` use integer cents. The raw amount total includes every quantifiable imported amount in its currency, including duplicate copies and signed invalid values. A value outside the supported monetary basis, such as CAD `12.345` or EUR `15.00`, remains in its exception row as entered and contributes to `raw_unquantified_records`. A blank raw total means the group has no quantifiable amounts. Duplicate classification takes precedence over invalid classification, with validation errors retained in the duplicate row.

For each currency and source type, **quantifiable raw amount = accepted + invalid + duplicate amounts**. For each payment currency, **accepted amount = confirmed + unresolved amounts**. SQL independently checks these equations, source-row coverage, the one-outcome partition of accepted payments, reference and currency evidence, and invoice balances before producing reports. Partial payments count toward confirmed links. Overpaid payments remain unresolved but have identified invoices, so the unmatched payment count excludes them. The summary's ambiguity count includes candidate ties, references to duplicate invoices, and normalization-collision rows.

For example, synthetic invoice `SYN-1003` is CAD 1,000.00 and receives CAD 600.00 and CAD 400.00. The match report shows two confirmed links and the invoice status shows 100,000 confirmed cents and zero outstanding. `SYN-1004` is CAD 80.00 with CAD 95.00 linked, so its invoice status shows 1,500 cents of excess and its two payments remain unresolved.

| Demo payment controls | Quantifiable raw | Accepted | Confirmed | Unresolved |
| --- | ---: | ---: | ---: | ---: |
| CAD | 1,797.00 | 1,687.00 | 1,220.00 | 467.00 |
| USD | 302.35 | 259.35 | 112.35 | 147.00 |

## Architecture

1. Python's CSV reader loads source records and validates headers and fields. Normalization prepares identifiers, dates, currencies, and exact minor units.
2. DuckDB loads a parameterized JSON batch under an explicit SQL schema, then classifies duplicates and reference routes, aggregates settlement groups, and computes review candidates and financial controls in memory.
3. The engine checks financial and row-level invariants, then returns ordered, immutable result tables. The CLI and CSV/Jinja2 renderer consume those tables independently of the SQL pipeline.

[Ingestion](src/reconcile_engine/ingestion.py) · [Engine](src/reconcile_engine/engine.py) · [SQL queries](src/reconcile_engine/queries) · [Reporting](src/reconcile_engine/reporting.py)

## SQL Highlights

**Windowed duplicate detection** preserves every source row while measuring key frequency, distinct original IDs, and distinct payloads in one logical partition. Running the windows before validation filtering catches an identifier collision even when one source row is invalid. [identifiers.sql](src/reconcile_engine/queries/identifiers.sql)

```sql
count(*) OVER identity_group AS identifier_count,
count(DISTINCT record_id) OVER identity_group AS original_id_count,
count(DISTINCT raw_record) OVER identity_group AS payload_count
-- WINDOW identity_group AS (PARTITION BY record_kind, identifier)
```

**Reference routing and settlement** use left joins to retain orphan references, then aggregate eligible payments before making any allocation. The settlement CTE uses an inner join for invoices with payment groups and an anti-join for unmatched invoices. A second anti-join derives unresolved payments from the confirmed payment set. [routes.sql](src/reconcile_engine/queries/routes.sql) · [settlements.sql](src/reconcile_engine/queries/settlements.sql) · [outcomes.sql](src/reconcile_engine/queries/outcomes.sql)

```sql
WITH linked_groups AS (
    SELECT invoice_source_row, count(*) AS payment_count, sum(payment_minor) AS linked_minor
    FROM payment_routes
    WHERE route = 'linked'
    GROUP BY invoice_source_row
)
SELECT i.source_row, i.amount_minor, 0 AS payment_count, 0 AS linked_minor
FROM accepted_invoices i
ANTI JOIN linked_groups g ON i.source_row = g.invoice_source_row
```

**Financial controls and integrity** use filtered aggregates to keep accepted, invalid, and duplicate amounts distinct by currency. The checks query uses `GROUP BY` and `HAVING` over signed row-identity sets to detect missing or double-allocated rows even when aggregate counts agree. [audit.sql](src/reconcile_engine/queries/audit.sql) · [checks.sql](src/reconcile_engine/queries/checks.sql)

```sql
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'accepted'), 0) AS accepted_minor,
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'invalid'), 0) AS invalid_minor,
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'duplicate'), 0) AS duplicate_minor
```

Run `EXPLAIN ANALYZE` on the production settlement query against a representative synthetic batch. The local plan showed a `PERFECT_HASH_GROUP_BY` for payment aggregation and a `HASH_JOIN` with join type `ANTI` for unmatched invoices. The plan includes actual row counts and operator timings. [DuckDB profiling documentation](https://duckdb.org/docs/stable/sql/statements/profiling)

```sh
python -X utf8 scripts/benchmark.py --sizes 1000 --repeat 1 --explain
```

## Development and benchmark

```sh
python -m pip install -e ".[dev]"
ruff check .
ruff format --check .
mypy
python -m pytest
python scripts/benchmark.py --sizes 1000 20000 --repeat 3
```

The benchmark generates deterministic CSVs and reports median ingestion, reconciliation, and combined runtimes. Reconciliation includes DuckDB staging, matching, integrity checks, and materializing result tables. CSV generation and report-file writing are outside the timed interval. [Benchmark script](scripts/benchmark.py) · [CI workflow](.github/workflows/ci.yml)

Measured locally on Windows 11 AMD64 with 12 logical CPUs, CPython 3.12.16, and DuckDB 1.5.6 using one DuckDB thread. Times are medians from three runs.

| Invoice rows | Payment rows | Ingestion | Reconciliation | Total | Settled / unmatched invoices | Confirmed / unmatched payments |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1,000 | 1,250 | 0.054 s | 0.360 s | 0.420 s | 250 / 500 | 500 / 250 |
| 20,000 | 25,000 | 1.158 s | 3.048 s | 4.213 s | 5,000 / 10,000 | 10,000 / 5,000 |

## Limits

Version 1 processes one invoice export and one payment export per batch and holds the results in memory. It supports same-currency positive invoices and payments, with one explicit invoice reference per payment. Refunds, chargebacks, credit notes, adjustments, foreign exchange, and many-to-many allocation are outside its scope. Review candidates and overpaid groups require a human decision before posting. Common amounts can produce many review candidates when customer IDs are absent.
