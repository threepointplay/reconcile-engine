# Standalone reconciliation engine

The [Python CLI](../README.md#standalone-cli) and the V3 processing service share the same CSV ingestion, DuckDB pipeline, and report writer. The pipeline processes one invoice export and one payment export per run and holds data and results in memory. Common amounts can produce large candidate sets when customer identifiers are absent. The workspace adds run-scoped financial decisions and current balances. [V3 financial authority](v3-architecture.md#financial-authority)

## Pipeline

```mermaid
flowchart TD
    A[Invoice CSV] --> C[Parse, validate and normalize]
    B[Payment CSV] --> C
    C --> D[DuckDB reconciliation pipeline]
    D --> E[Financial integrity checks]
    E --> F[Six original CSV tables]
    E --> G[Eligible missing-reference review candidates]
    G --> H{AI review enabled?}
    H -->|Yes| I[LLM ranking or abstention]
    I --> J[Local candidate and evidence validation]
    J --> K[Separate AI advisory CSV]
    F --> L[HTML audit report]
    K --> L
    H -->|No| L
```

The optional LLM layer runs after the deterministic engine completes its integrity checks. It receives eligible candidates and selected text evidence and returns structured recommendations or abstentions. The engine produces original confirmations and balances. The V3 application can separately record explicit, transactionally validated exact settlements. Deterministic results can still publish when the provider fails or the response is invalid.

## Deterministic reconciliation

The pipeline combines Python's CSV parsing and exact monetary validation with a DuckDB SQL reconciliation engine. It stages a parameterized batch, classifies identity conflicts and reference routes, aggregates invoice settlements, computes review candidates, and checks row-level and monetary invariants before generating reports.

[Ingestion](../src/reconcile_engine/ingestion.py) · [Reconciliation engine](../src/reconcile_engine/engine.py) · [SQL pipeline](../src/reconcile_engine/queries) · [Reporting](../src/reconcile_engine/reporting.py)

### Matching decisions

| Situation | Engine behavior |
| --- | --- |
| Valid unique invoice reference, same currency, and consistent supplied customer IDs | Include the payment in the invoice's eligible group. |
| Explicit reference with contradictory normalized customer IDs | Preserve the payment as a `customer_mismatch` exception with its original reference and related invoice. |
| Payments total less than invoice | Record confirmed links and the remaining invoice balance. |
| Multiple payments total exactly the invoice | Confirm a split settlement. |
| Eligible linked payments exceed invoice amount | Flag the overpaid group. All eligible linked payments in that group remain unresolved. |
| Duplicate IDs or normalization collisions | Quarantine the entire affected identity group, including invalid rows. |
| Missing invoice reference | Suggest unconfirmed candidates under strict amount, currency, and date rules. |
| Unknown, invalid, duplicate, or cross-currency reference | Route to a specific exception category. |

For review-only suggestions, an unreferenced payment must have the same currency and exact amount as a still-unmatched invoice, fall within the configured absolute date window, and match the normalized customer ID when one is supplied. Candidate rows remain unconfirmed whether the engine finds one or several.

Customer consistency is evaluated per payment before grouping by invoice. Contradictory payments stay outside the group's payment count and balance. The remaining eligible payments can still produce a partial, exact, split, or overpaid outcome. A blank or absent payment customer ID keeps the existing explicit-reference behavior. Invoices require a customer ID.

Identifiers use leading and trailing whitespace trimming and Unicode case folding. Internal whitespace, punctuation, and leading zeros are retained. Distinct original IDs that normalize to one identifier are treated as ambiguous.

## Financial integrity by design

Money is parsed with Python `Decimal` and represented internally as **integer minor units** (cents), avoiding binary floating-point rounding in settlement calculations. The current model accepts positive **CAD and USD** amounts with at most two decimal places. It quarantines invalid amounts and unsupported currencies.

The engine checks the raw amount against the recorded dispositions for each supported currency and source type.

```text
Quantifiable raw amount = Accepted + Invalid + Duplicate amounts
```

It also checks the split between confirmed and unresolved payment amounts in each currency.

```text
Accepted payment amount = Confirmed + Unresolved payment amounts
```

SQL checks enforce row coverage, exclusive payment outcomes, invoice balances, and valid reference, currency, and customer evidence. The raw total includes quantifiable invalid and duplicate records. Rows whose amounts fall outside the supported monetary basis appear in exceptions and are counted separately. A run can pass all controls and still report unresolved transactions.

In the synthetic demo, invoice `SYN-1003` is **CAD 1,000.00**. Two payments of **CAD 600.00** and **CAD 400.00** become two confirmed links and an outstanding balance of **zero**. Invoice `SYN-1004` is **CAD 80.00**, but its linked payments total **CAD 95.00**. The engine reports **CAD 15.00** excess and leaves both payments unresolved for review.

The demo produces these payment control totals.

| Currency | Quantifiable raw | Accepted | Confirmed | Unresolved |
| --- | ---: | ---: | ---: | ---: |
| CAD | 1,797.00 | 1,687.00 | 1,220.00 | 467.00 |
| USD | 302.35 | 259.35 | 112.35 | 147.00 |

## SQL engineering

DuckDB stages and classifies records, aggregates eligible payments, and verifies the outcomes.

**1. Window functions for duplicate and collision detection.** The engine counts all occurrences of a normalized identifier before filtering by validation status. This catches repeated identifiers on invalid rows. [Identifier classification](../src/reconcile_engine/queries/identifiers.sql)

```sql
count(*) OVER identity_group AS identifier_count,
count(DISTINCT record_id) OVER identity_group AS original_id_count,
count(DISTINCT raw_record) OVER identity_group AS payload_count
-- WINDOW identity_group AS (PARTITION BY record_kind, identifier)
```

**2. CTEs, grouping, and anti-joins for settlement routing.** The engine aggregates eligible linked payments by invoice. An anti-join retains invoices with no linked group. [Routing](../src/reconcile_engine/queries/routes.sql) · [Settlements](../src/reconcile_engine/queries/settlements.sql) · [Outcomes](../src/reconcile_engine/queries/outcomes.sql)

```sql
WITH linked_groups AS (
    SELECT invoice_source_row,
           count(*) AS payment_count,
           sum(payment_minor) AS linked_minor
    FROM payment_routes
    WHERE route = 'linked'
    GROUP BY invoice_source_row
)
SELECT i.source_row, i.amount_minor,
       0 AS payment_count, 0 AS linked_minor
FROM accepted_invoices i
ANTI JOIN linked_groups g
    ON i.source_row = g.invoice_source_row
```

**3. Conditional aggregates and independent audit queries.** The engine sums financial dispositions separately. Additional checks use grouped row identities to detect missing or double-accounted records, including cases where aggregate totals agree. [Audit](../src/reconcile_engine/queries/audit.sql) · [Checks](../src/reconcile_engine/queries/checks.sql)

```sql
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'accepted'), 0) AS accepted_minor,
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'invalid'), 0) AS invalid_minor,
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'duplicate'), 0) AS duplicate_minor
```

Inspect the settlement query plan with this command.

```bash
python -X utf8 scripts/benchmark.py --sizes 1000 --repeat 1 --explain
```

The reported local `EXPLAIN ANALYZE` plan used `PERFECT_HASH_GROUP_BY` for payment aggregation and an anti `HASH_JOIN` for unmatched invoices. See [DuckDB's profiling reference](https://duckdb.org/docs/stable/sql/statements/profiling).

## Performance

The deterministic synthetic benchmark times **CSV ingestion + in-memory reconciliation** (DuckDB staging, matching, financial checks, and result materialization). CSV generation and writing the finished report files are excluded.

| Invoice rows | Payment rows | Ingestion | Reconciliation | Combined median |
| ---: | ---: | ---: | ---: | ---: |
| 1,000 | 1,250 | 0.054 s | 0.360 s | **0.420 s** |
| **20,000** | **25,000** | **1.158 s** | **3.048 s** | **4.213 s** |

*Historical standalone measurements on Windows 11 AMD64 with 12 logical CPUs, CPython 3.12.16, DuckDB 1.5.6, one DuckDB thread, and three runs. These medians describe the synthetic workload.*

Reproduce the standalone benchmark.

```bash
python scripts/benchmark.py --sizes 1000 20000 --repeat 3
```

[Benchmark script](../scripts/benchmark.py)

## Input contract

| Input CSV | Required columns | Optional columns |
| --- | --- | --- |
| Invoices | `invoice_id`, `customer_id`, `invoice_date`, `amount`, `currency` | Extra fields retained in exception payloads. |
| Payments | `payment_id`, `invoice_reference`, `payment_date`, `amount`, `currency` | `customer_id`, `description`, additional fields. |

CSV headers are case-sensitive (column order is flexible). Files use comma separators, UTF-8 with optional BOM, and dates in `YYYY-MM-DD` format. Blank payment references are allowed and treated as missing. Recoverable row errors retain their raw fields and physical CSV source-line numbers. Missing, unreadable, or structurally malformed files stop processing. A header-only file represents an empty batch.

Monetary values must be positive plain decimals with at most two fractional digits. The engine quarantines excess precision, zero or negative amounts, unsupported currencies, and out-of-range values. A record supports up to **9,223,372,036,854,775,807** minor units. DuckDB widens aggregate sums to `HUGEINT`. Output fields suffixed `_minor` are integer cents.

## Report outputs

| File | Why it's useful |
| --- | --- |
| `report.html` | Portable visual summary with controls, exception categories, and traceable examples. |
| `matches.csv` | Confirmed invoice–payment links, match rules, amounts, and both source records. |
| `invoice_status.csv` | Confirmed/linked amounts, outstanding balances or excess, and invoice provenance. |
| `exceptions.csv` | Unresolved payments, unsettled invoices, quarantined records, and reasons. |
| `review_candidates.csv` | Unconfirmed matches for manual investigation. |
| `control_totals.csv` | Monetary and record counts by currency, source type, and outcome. |
| `summary.csv` | Import and reconciliation counts, duplicates, and ambiguity totals. |
| `ai_review.csv` (optional) | Advisory rankings, evidence, abstentions, and request diagnostics. |

The included [standalone report preview](../examples/report-preview.png) uses the synthetic example inputs. The CLI returns exit code 0 when reconciliation and report publication succeed, including runs that report exceptions. Exit code 1 signals a processing or reporting failure. Exit code 2 signals invalid CLI arguments.

## Historical verification

V2 verification passed 85 pytest tests including 55 existing regressions, along with Ruff and mypy. The historical live standalone LLM demo and offline run produced byte-identical deterministic CSVs. [V3 release verification](v3-development.md#recorded-verification) · [Standalone LLM experiments](llm-evaluation.md)
