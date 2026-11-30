# Reconcile Engine

**From disconnected payment exports to reconciled, auditable records.**

Invoices say what customers owe. Payment exports say what arrived. **Reconcile Engine** connects the two using a rules-driven Python and DuckDB pipeline: it confirms defensible matches, calculates partial and split settlements, flags anything ambiguous, and accounts for every accepted payment cent.

Unlike a fuzzy matcher, it **doesn't silently guess** where money belongs. Uncertain transactions stay unresolved, with review candidates and a traceable explanation of why.

**Python 3.12+ · DuckDB SQL · Typer CLI · Jinja2 · pytest · Ruff · mypy · GitHub Actions**

## See the result

![Generated reconciliation report showing settlement counts, currency controls, exceptions, and source-line references](examples/report-preview.png)

Run the included synthetic dataset to generate a standalone HTML dashboard and six CSV exports. The demo starts with **18 invoice rows and 23 payment rows** and produces:

| Confirmed payment links | Fully settled invoices | Partially settled invoices | Overpaid groups |
| ---: | ---: | ---: | ---: |
| **5** | **3** | **1** | **1** |

The same run also surfaces duplicate exports, normalization collisions, missing references, currency mismatches, invalid amounts, and payments needing human review. These are **synthetic examples**, not customer data.

## What it does

- **Matches on evidence.** Confirms payments only when a normalized invoice reference uniquely identifies a valid invoice in the same currency.
- **Handles real settlement patterns.** Supports single payments, partial payments, and multiple payments against one invoice. Overpaid groups are flagged rather than automatically allocated.
- **Makes exceptions actionable.** Separately identifies duplicates, invalid records, unknown or conflicting references, and optional review candidates for unreferenced payments.
- **Preserves an audit trail.** Carries original identifiers, CSV source-line locations, amounts, matching rules, and exception reasons into the outputs.
- **Checks the money.** Reconciles raw, accepted, quarantined, confirmed, and unresolved amounts with independent SQL integrity checks.

## How it works

```mermaid
flowchart LR
    A[Invoice CSV] --> C[Parse and validate]
    B[Payment CSV] --> C
    C --> D[Normalize IDs and amounts]
    D --> E[DuckDB SQL pipeline]
    E --> F[Reference routing and settlements]
    F --> G[Financial integrity checks]
    G --> H[CSV audit exports]
    G --> I[Standalone HTML report]
```

The pipeline combines Python's CSV parsing and exact monetary validation with a DuckDB SQL reconciliation engine. It stages a parameterized batch, classifies identity conflicts and reference routes, aggregates invoice settlements, computes review candidates, and checks row-level and monetary invariants before generating reports.

[Ingestion](src/reconcile_engine/ingestion.py) · [Reconciliation engine](src/reconcile_engine/engine.py) · [SQL pipeline](src/reconcile_engine/queries) · [Reporting](src/reconcile_engine/reporting.py)

### Matching decisions

| Situation | Engine behavior |
| --- | --- |
| Valid unique invoice reference; same currency | Confirm eligible payment link(s). |
| Payments total less than invoice | Record confirmed links and the remaining invoice balance. |
| Multiple payments total exactly the invoice | Confirm a split settlement. |
| Linked payments exceed invoice amount | Flag the overpaid group; **all its payments remain unresolved** pending review. |
| Duplicate IDs or normalization collisions | Quarantine the entire affected identity group, including invalid rows. |
| Missing invoice reference | Suggest candidates under strict amount/currency/date rules; **do not auto-match**. |
| Unknown, invalid, duplicate, or cross-currency reference | Route to a specific exception category. |

For review-only suggestions, an unreferenced payment must have the same currency and exact amount as a still-unmatched invoice, fall within the configured absolute date window, and match the normalized customer ID when one is supplied. **Even one suggested candidate is not automatically confirmed.**

Identifiers use leading/trailing whitespace trimming and Unicode case folding; internal whitespace, punctuation, and leading zeros are retained. Distinct original IDs that normalize to one identifier are treated as ambiguous.

## Try it locally

Requires Python **3.12+**. From the repository root:

```bash
python -m venv .venv
# macOS / Linux:
source .venv/bin/activate
# Windows PowerShell instead:
# .\.venv\Scripts\Activate.ps1

python -m pip install .
reconcile run --invoices examples/invoices.csv --payments examples/payments.csv --output reports/demo
```

Open **`reports/demo/report.html`** in your browser. Inspect [the invoice input](examples/invoices.csv) and [payment input](examples/payments.csv) to follow individual records into the output.

Use `reconcile run --help` for options, including `--review-window-days N` (default **7**, or **0** for same-day candidates). Exit code **0** means processing and integrity checks passed, **even if business exceptions were reported**. Exit code **1** signals a fatal processing/reporting error; **2** indicates invalid CLI arguments.

### Outputs

| File | Why it's useful |
| --- | --- |
| `report.html` | Portable visual summary with controls, exception categories, and traceable examples. |
| `matches.csv` | Confirmed invoice–payment links, match rules, amounts, and both source records. |
| `invoice_status.csv` | Confirmed/linked amounts, outstanding balances or excess, and invoice provenance. |
| `exceptions.csv` | Unresolved payments, unsettled invoices, quarantined records, and reasons. |
| `review_candidates.csv` | Possible—but **unconfirmed**—matches for manual investigation. |
| `control_totals.csv` | Monetary and record counts by currency, source type, and outcome. |
| `summary.csv` | Import and reconciliation counts, duplicates, and ambiguity totals. |

## Financial integrity by design

Money is parsed with Python `Decimal` and represented internally as **integer minor units** (cents), avoiding binary floating-point rounding in settlement calculations. The current model accepts positive, two-decimal **CAD and USD** amounts; invalid amounts and unsupported currencies are quarantined.

For every supported currency and source type, the engine verifies:

```text
Quantifiable raw amount = Accepted + Invalid + Duplicate amounts
```

For every accepted payment currency, it also verifies:

```text
Accepted payment amount = Confirmed + Unresolved payment amounts
```

These are backed by SQL checks for row coverage, exclusive payment outcomes, invoice balances, and valid reference/currency evidence. The raw total includes quantifiable invalid and duplicate records; amounts that cannot be expressed in the supported monetary basis are retained in exceptions and counted separately. A successful run means the controls hold—not that every transaction was matched.

**Example:** Invoice `SYN-1003` is **CAD 1,000.00**. Two payments of **CAD 600.00** and **CAD 400.00** become two confirmed links and an outstanding balance of **zero**. Invoice `SYN-1004` is **CAD 80.00**, but its linked payments total **CAD 95.00**; the engine reports **CAD 15.00** excess and leaves both payments unresolved for review.

The demo's payment control totals are:

| Currency | Quantifiable raw | Accepted | Confirmed | Unresolved |
| --- | ---: | ---: | ---: | ---: |
| CAD | 1,797.00 | 1,687.00 | 1,220.00 | 467.00 |
| USD | 302.35 | 259.35 | 112.35 | 147.00 |

## SQL engineering

DuckDB performs the substantive reconciliation work; SQL is not just a storage layer. Three examples from the implementation illustrate the approach:

**1. Window functions for duplicate and collision detection.** Counts are computed *before* validation filtering, so an invalid row cannot hide a repeated identifier. [Source: `identifiers.sql`](src/reconcile_engine/queries/identifiers.sql)

```sql
count(*) OVER identity_group AS identifier_count,
count(DISTINCT record_id) OVER identity_group AS original_id_count,
count(DISTINCT raw_record) OVER identity_group AS payload_count
-- WINDOW identity_group AS (PARTITION BY record_kind, identifier)
```

**2. CTEs, grouping, and anti-joins for settlement routing.** Eligible linked payments are aggregated by invoice; anti-joins retain invoices with no linked group instead of accidentally dropping them. [Routing](src/reconcile_engine/queries/routes.sql) · [Settlements](src/reconcile_engine/queries/settlements.sql) · [Outcomes](src/reconcile_engine/queries/outcomes.sql)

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

**3. Conditional aggregates and independent audit queries.** Financial dispositions are summed separately, while additional checks use grouped row identities to detect missing or double-accounted records—even when headline totals happen to agree. [Audit](src/reconcile_engine/queries/audit.sql) · [Checks](src/reconcile_engine/queries/checks.sql)

```sql
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'accepted'), 0) AS accepted_minor,
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'invalid'), 0) AS invalid_minor,
coalesce(sum(amount_minor) FILTER (WHERE disposition = 'duplicate'), 0) AS duplicate_minor
```

For a reproducible query-plan inspection, run:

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

*Reported local measurements: Windows 11 AMD64, 12 logical CPUs, CPython 3.12.16, DuckDB 1.5.6, one DuckDB thread, three runs. These are workload-specific medians, not production throughput guarantees.*

Reproduce the benchmark:

```bash
python scripts/benchmark.py --sizes 1000 20000 --repeat 3
```

[Benchmark script](scripts/benchmark.py)

## Input contract

| Input CSV | Required columns | Optional columns |
| --- | --- | --- |
| Invoices | `invoice_id`, `customer_id`, `invoice_date`, `amount`, `currency` | Extra fields retained in exception payloads. |
| Payments | `payment_id`, `invoice_reference`, `payment_date`, `amount`, `currency` | `customer_id`, `description`, additional fields. |

CSV headers are case-sensitive (column order is flexible). Files use comma separators, UTF-8 with optional BOM, and dates in `YYYY-MM-DD` format. Blank payment references are allowed and treated as missing. Recoverable row errors are preserved with raw fields and physical CSV source-line numbers; missing/unreadable or structurally malformed files stop processing. A header-only file represents an empty batch.

Monetary values must be positive plain decimals with at most two fractional digits; excess precision, zero/negative amounts, unsupported currencies, and out-of-range values are quarantined. A record supports up to **9,223,372,036,854,775,807** minor units; DuckDB widens aggregate sums to `HUGEINT`. Output fields suffixed `_minor` are integer cents.

## Quality checks

```bash
python -m pip install -e ".[dev]"
ruff check .
ruff format --check .
mypy
python -m pytest
```

The repository includes automated tests and a [GitHub Actions workflow](.github/workflows/ci.yml). The CLI returns an error if reconciliation integrity checks fail rather than silently producing a successful report.

## Scope and limitations

This is a **batch reconciliation engine**, not a general ledger or payment-posting system. Version 1 processes one invoice export and one payment export per run and holds data/results in memory. It supports positive same-currency transactions and one explicit invoice reference per payment. It does **not** perform FX conversion, handle refunds, chargebacks, credits or adjustments, or solve general many-to-many allocations. Overpayments and review candidates require human decisions; common amounts can produce large candidate sets when customer IDs are absent.
