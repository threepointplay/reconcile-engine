# Reconcile Engine

**A local financial operations workspace for reconciling invoices and payments.**

Import a pair of CSVs, follow the reconciliation job, and investigate exceptions against original records and eligible invoices. Review decisions and exact settlements are recorded with operator, evidence, and audit history. PostgreSQL keeps prior runs and their original exports available for inspection.

**Design principle: AI recommends; deterministic financial rules decide.**

Reconcile Engine uses Java 21 and Spring Boot for workflow and persistence, Angular for the workspace, and the existing Python and DuckDB engine for reconciliation. The standalone Typer CLI supports the same deterministic engine, reports, and optional Llama 3 or compatible Chat Completions review.

## Run the workspace

With Docker and Compose installed, start the stack from the repository root.

```bash
docker compose up --build
```

Open `http://127.0.0.1:8080`. In **Import files**, use [invoices.csv](examples/invoices.csv) and [payments.csv](examples/payments.csv) to run the synthetic example. Open **Exceptions** to inspect a payment and its eligible invoices. **Audit log** tracks processing, review decisions, and allocations. The run summary shows current balances and provides downloads of the original engine artifacts. The default deterministic workflow requires no model.

| Workflow | Where to look |
| --- | --- |
| Import CSVs and follow asynchronous job status | [Run submission and history](backend/src/main/java/io/reconcile/workspace/runs) · [Worker and result publishing](backend/src/main/java/io/reconcile/workspace/processing) |
| Investigate exceptions and record decisions | [Angular investigation workspace](frontend/src/app/review) · [Review transactions](backend/src/main/java/io/reconcile/workspace/review) |
| Verify data ownership and financial controls | [Architecture and integrity](docs/v3-architecture.md) · [Flyway migrations](backend/src/main/resources/db/migration) |
| Integrate with the local API | `http://127.0.0.1:8080/swagger-ui/index.html` · [Processing contract](docs/v3-processor-contract.md) |
| Develop and verify the stack | [Local setup and test commands](docs/v3-development.md) |

The workspace is single-user or shared by trusted operators on the same machine. Actor IDs are entered by operators. See the [workspace scope](docs/v3-architecture.md#scope) for operational and financial limits.

![Workspace overview showing per-currency balances and recent runs from the synthetic example](docs/v3-overview.png)

[See the exception investigation workspace](docs/v3-investigation.png).

V3 release verification passed 96 Python tests, 31 Java tests including 22 PostgreSQL integration tests, five Angular tests, and both Playwright workflows against the local Nginx stack. AI-disabled and unavailable-provider runs preserved the deterministic outputs. Live structured inference and Docker runtime verification remain open. See the [verification matrix](docs/v3-development.md#recorded-verification).

## Run-scoped financial state

Each run preserves the original input files, engine snapshot, and report downloads. The exception queue shows the original engine outcome, current review allocation, and review workflow state. A payment and invoice can be allocated by review while the original reports continue to show their outcomes at processing time.

The application calculates current balances from the original engine confirmations and explicitly authorized exact settlements. Each settlement applies to one eligible payment and one invoice in the same run. Cross-run allocation and posting to external ledgers are outside the workspace's scope. See the [financial authority and scope](docs/v3-architecture.md#financial-authority).

## Standalone engine benchmarks

| Deterministic reconciliation | AI exception review | Software reliability |
| --- | --- | --- |
| 45,000 synthetic records in 4.213 s | 8 of 12 labelled matches recovered | 85 passing tests, including 55 existing regressions |
| Exact monetary accounting in integer cents | 66.7% recall and precision on 18 synthetic cases | All six authoritative CSVs byte-identical with and without AI in the live demo |

These historical results cover the standalone engine and advisory benchmark. The deterministic runtime excludes AI inference and report writing. The 18-case development evaluation yielded four false recommendations and one rejected response. Local inference incurred no API fees and had a median review latency of 9.95 seconds per case. See [benchmark results](#measured-benchmark-results) and [limitations](#scope-and-limitations).

## Standalone engine architecture

```mermaid
flowchart TD
    A[Invoice CSV] --> C[Parse, validate and normalize]
    B[Payment CSV] --> C
    C --> D[DuckDB reconciliation pipeline]
    D --> E[Financial integrity checks]
    E --> F[Six authoritative CSV exports]
    E --> G[Eligible missing-reference review candidates]
    G --> H{AI review enabled?}
    H -->|Yes| I[LLM ranking or abstention]
    I --> J[Local candidate and evidence validation]
    J --> K[Separate AI advisory CSV]
    F --> L[HTML audit report]
    K --> L
    H -->|No| L
```

The optional AI layer operates only after the deterministic engine completes its integrity checks. It receives eligible candidates and selected text evidence, returns structured recommendations or abstentions, and cannot confirm payment links or calculate settlements. Invalid responses and provider failures do not prevent publication of valid deterministic results.

## AI evaluation at a glance

| Method | Decision accuracy | Precision | Recall |
| --- | ---: | ---: | ---: |
| Deterministic unique | 33.3% | 33.3% | 8.3% |
| Fuzzy text | 44.4% | **75.0%** | 25.0% |
| Character trigram vectors | 55.6% | 66.7% | 50.0% |
| Dense vectors from Llama 3 | 44.4% | 50.0% | 33.3% |
| LLM ranking with Llama 3 | **61.1%** | 66.7% | **66.7%** |

On the 18-case synthetic development corpus, LLM ranking recovered two more labelled matches than character trigram similarity (8 versus 6), but had lower precision than fuzzy text and substantially higher latency. This trade-off motivates advisory review rather than automatic settlement. The corpus informed the prompt and instruction screening, so a larger independent evaluation is needed.

[Run locally](#try-it-locally) · [AI setup and safeguards](#optional-ai-exception-review-v2) · [Full AI benchmark](#measured-benchmark-results) · [SQL engineering](#sql-engineering) · [Deterministic performance](#performance)

## See the result (deterministic demo)

![Generated reconciliation report showing settlement counts, currency controls, exceptions, and source-line references](examples/report-preview.png)

Run the included synthetic dataset to generate a standalone HTML dashboard and six CSV exports. The demo starts with **18 invoice rows and 23 payment rows** and produces:

| Confirmed payment links | Fully settled invoices | Partially settled invoices | Overpaid groups |
| ---: | ---: | ---: | ---: |
| **5** | **3** | **1** | **1** |

The same run also surfaces duplicate exports, normalization collisions, missing references, currency mismatches, invalid amounts, and payments needing human review. These are **synthetic examples**, not customer data.

## What it does

- **Matches on evidence.** A normalized invoice reference must uniquely identify a valid, same-currency invoice. If the payment supplies a customer ID, its normalized value must agree with the invoice's.
- **Handles real settlement patterns.** Supports single payments, partial payments, and multiple payments against one invoice. Overpaid groups are flagged rather than automatically allocated.
- **Makes exceptions actionable.** Separately identifies duplicates, invalid records, unknown or conflicting references, and optional review candidates for unreferenced payments.
- **Preserves an audit trail.** Carries original identifiers, CSV source-line locations, amounts, matching rules, and exception reasons into the outputs.
- **Checks the money.** Reconciles raw, accepted, quarantined, confirmed, and unresolved amounts with independent SQL integrity checks.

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
| `ai_review.csv` (optional) | Separate advisory rankings, evidence, abstentions, and request diagnostics; never authoritative settlements. |

## Optional AI exception review (V2)

The standalone AI review can rank eligible invoices for a human investigating a missing-reference payment. It runs after the existing SQL integrity checks and uses the same candidate list as `review_candidates.csv`. Engine confirmations and balances come from the deterministic pipeline. The V3 application can record a separate, explicitly authorized exact settlement.

### Integration boundaries

| Existing boundary | V2 integration |
| --- | --- |
| `ingestion.py` stores all supplied fields in each `SourceRow.raw_record`. Payment descriptions are optional. Invoice descriptions, customer names, and purchase orders can already be supplied as extra headers. | Read `description`, `customer_name`, and `purchase_order` from either CSV. All are optional. |
| `candidates.sql` limits review to accepted payments with a missing reference and accepted, unmatched invoices with exact amount and currency, within the date window and with the same customer ID when supplied. | Use the existing candidates by source file, line, and ID. Rank only this set. Missing-reference payments with zero candidates receive a local abstention. |
| `audit.sql` and `checks.sql` define exception categories and verify row coverage, controls, outcome exclusivity, and invoice balances. `ReconciliationResult` holds the six authoritative tables. | Reconcile and verify first, analyze read-only candidate cases, then pass a separate advisory table to reporting. |
| `reporting.py` stages and publishes six CSVs and a standalone HTML report. | With `--ai-review`, publish `ai_review.csv` and a linked HTML section in the same report transaction. The six existing CSVs keep their original schemas and values. |

The additional CSV has a row for each ranked invoice or a status row for each abstained, unavailable, or skipped payment. It includes payment and invoice source lines, eligible count, rank, selected source excerpts, and differences in dates and supplied metadata. It records the prompt version and, for attempted calls, the configured model, served model when returned, latency, and token counts when reported. Request metrics appear once per payment. An apostrophe protects text with a leading spreadsheet formula prefix. A later deterministic run removes a previously linked companion CSV from that output directory as part of publishing.

### Run a synthetic demonstration

Run the offline benchmark to create a synthetic batch with comparable metadata, then configure a local chat endpoint with a model already available on the server.

```powershell
python scripts/benchmark_ai_review.py --dataset-dir reports/ai-synthetic
$env:RECONCILE_AI_ENDPOINT = "http://127.0.0.1:11434/v1/chat/completions"
$env:RECONCILE_AI_MODEL = "llama3:latest"
$env:RECONCILE_AI_TIMEOUT = "75"
reconcile run --invoices reports/ai-synthetic/invoices.csv --payments reports/ai-synthetic/payments.csv --output reports/ai-demo --ai-review
```

The bundled adapter uses Chat Completions with strict JSON Schema and accepts a compatible endpoint and model. A hosted HTTPS endpoint requires `RECONCILE_AI_API_KEY`. Loopback endpoints can run without a key. The `ReviewProvider` protocol also supports other adapters in Python. Omit `--ai-review` for the original, offline workflow. [Chat Completions structured output](https://developers.openai.com/api/docs/guides/structured-outputs?api-mode=chat) · [Ollama API compatibility](https://docs.ollama.com/api/openai-compatibility)

### Evidence and failure handling

- The provider receives case-local candidate aliases, relative date distances, and up to 200 characters from each allowlisted field. Dedicated fields for source paths, record IDs, exact dates, amounts, and currencies stay local. Text normalization removes control characters and masks common email, URL, and long digit patterns. Allowed text can still include customer names, purchase order codes, identifiers, and other sensitive details embedded in free text. Treat the resulting advisory CSV and HTML as sensitive artifacts.
- The prompt treats field values as untrusted. A local check abstains on overt commands to override rules or select a candidate alias. The provider has no tools. Each response is checked locally for exact shape, allowed outcome, unique eligible IDs, and a source-backed evidence reference that belongs to each ranked invoice. The engine supplies the quotes and discrepancy text from the local record. The text check is heuristic, and a valid evidence reference proves provenance only. Its relevance and any recommendation still require human judgment.
- Cases with empty, oversized, or indistinguishable candidate sets, or missing comparable text, can abstain before a request. The default limit is 25 requests per run, adjustable with `--ai-max-requests`. Case processing is serial, in payment source order. Candidate sets above eight receive an abstention without truncation.
- Requests use HTTPS for remote providers, block redirects, and use a bounded response size and an I/O timeout of 15 seconds by default. Refusals, malformed or incomplete responses, and HTTP and network failures are recorded as unavailable. Failed responses produce no recommendations. The CLI still publishes the deterministic reports and succeeds if reconciliation and report publication succeed. There are no automatic retries.

### Synthetic benchmark method

`scripts/benchmark_ai_review.py` writes the inputs and independent labels to a temporary directory. Use `--dataset-dir` to keep them in a new directory. The 18 cases include purchase orders, customer aliases and typos, paraphrases, negation, conflicting and identical evidence, an injection attempt, and eligibility limits. The batch has 12 labelled matches. The deterministic candidate list contains 10 of those 12. The date and currency filters each exclude one.

- **Deterministic unique** recommends the sole eligible invoice for scoring purposes. The real engine keeps those candidates unconfirmed.
- **Fuzzy text** uses the strongest pairwise character similarity with a 0.63 minimum and 0.08 lead over the runner-up.
- **Embedding similarity** uses cosine similarity on character trigram vectors offline, with a 0.30 minimum and 0.08 lead. `--embedding-model` selects an embeddings API with a 0.55 minimum and 0.03 lead.
- **LLM ranking** uses the same provider, validator, and abstention path as the CLI. Scoring uses the top recommendation.

Decision accuracy counts correct recommendations and correct abstentions across all cases. Precision measures correct recommendations divided by recommendations. Recall measures correct recommendations divided by the 12 labelled matches. False recommendations include a wrong invoice on a labelled match and any recommendation on a case labelled for abstention. Unavailable cases appear separately and receive no credit. Latency measures per-case ranking after deterministic reconciliation and candidate construction. Optional prices are USD per million input or output tokens. Missing usage or prices appear as unknown for paid requests.

```powershell
python scripts/benchmark_ai_review.py --details
python scripts/benchmark_ai_review.py --llm --llm-input-price 0 --llm-output-price 0 --embedding-model llama3:latest --embedding-price 0 --embedding-timeout 75 --details
```

The embedding API defaults to the local Ollama `/v1/embeddings` endpoint. For another compatible server, pass `--embedding-endpoint` and set `RECONCILE_EMBEDDING_API_KEY` when credentials are required.

### Measured benchmark results

One local run used Python 3.12.16, Ollama 0.17.1, and `llama3:latest` (model ID `365c0bd3c000`) on Windows with a GTX 1650. The offline trigram row is from a separate run on the same synthetic cases. Latencies include local ranking and API time after deterministic reconciliation.

| Method | Decision accuracy | Precision | Recall | Abstention | Unavailable | False recommendations | Median / p95 latency (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Deterministic unique | 33.3% | 33.3% | 8.3% | 83.3% | 0 | 2 | 0.00 / 0.00 |
| Fuzzy text | 44.4% | 75.0% | 25.0% | 77.8% | 0 | 1 | 0.35 / 1.54 |
| Character trigram vectors | 55.6% | 66.7% | 50.0% | 50.0% | 0 | 3 | 0.31 / 2.87 |
| Dense vectors from Llama 3 | 44.4% | 50.0% | 33.3% | 55.6% | 0 | 4 | 2,606.31 / 4,423.37 |
| LLM ranking with Llama 3 | **61.1%** | 66.7% | **66.7%** | 27.8% | 1 | 4 | 9,945.68 / 22,256.99 |

Dense embeddings used 16 requests and 394 input tokens. LLM ranking used 13 requests, 6,308 input tokens, and 486 output tokens. Local inference incurred $0 in API fees. These figures exclude compute and electricity costs.

LLM ranking recovered eight of the 12 labelled matches, including the three paraphrased purposes and the case with a voided purchase order. The local instruction check withheld the explicit injection case before transmission. The model still recommended four wrong invoices across conflicting or weak evidence, unrelated text, and a date-gated case. The output validator rejected one response. Candidate eligibility and the review cap excluded three labelled invoices from ranking.

The small corpus informed the prompt and instruction check. Production evaluation still needs a larger held-out corpus, a dedicated embedding model, target-provider measurements, and assessment of evidence quality and provider data retention. This version covers missing-reference review. Multiple payments competing for one invoice, settlement allocation, and calibrated confidence are outside this scope.

## Deterministic reconciliation

The pipeline combines Python's CSV parsing and exact monetary validation with a DuckDB SQL reconciliation engine. It stages a parameterized batch, classifies identity conflicts and reference routes, aggregates invoice settlements, computes review candidates, and checks row-level and monetary invariants before generating reports.

[Ingestion](src/reconcile_engine/ingestion.py) · [Reconciliation engine](src/reconcile_engine/engine.py) · [SQL pipeline](src/reconcile_engine/queries) · [Reporting](src/reconcile_engine/reporting.py)

### Matching decisions

| Situation | Engine behavior |
| --- | --- |
| Valid unique invoice reference, same currency, and consistent supplied customer IDs | Include the payment in the invoice's eligible group. |
| Explicit reference with contradictory normalized customer IDs | Preserve the payment as a `customer_mismatch` exception with its original reference and related invoice. |
| Payments total less than invoice | Record confirmed links and the remaining invoice balance. |
| Multiple payments total exactly the invoice | Confirm a split settlement. |
| Eligible linked payments exceed invoice amount | Flag the overpaid group. All eligible linked payments in that group remain unresolved. |
| Duplicate IDs or normalization collisions | Quarantine the entire affected identity group, including invalid rows. |
| Missing invoice reference | Suggest candidates under strict amount/currency/date rules; **do not auto-match**. |
| Unknown, invalid, duplicate, or cross-currency reference | Route to a specific exception category. |

For review-only suggestions, an unreferenced payment must have the same currency and exact amount as a still-unmatched invoice, fall within the configured absolute date window, and match the normalized customer ID when one is supplied. **Even one suggested candidate is not automatically confirmed.**

Customer consistency is evaluated per payment before grouping by invoice. Contradictory payments stay outside the group's payment count and balance. The remaining eligible payments can still produce a partial, exact, split, or overpaid outcome. A blank or absent payment customer ID keeps the existing explicit-reference behavior. Invoices require a customer ID.

Identifiers use leading/trailing whitespace trimming and Unicode case folding; internal whitespace, punctuation, and leading zeros are retained. Distinct original IDs that normalize to one identifier are treated as ambiguous.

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

The reported V2 verification passed **85 tests (including 55 existing regressions)**, Ruff and mypy. The live AI demo and offline run produced byte-identical authoritative CSVs. The repository includes a [GitHub Actions workflow](.github/workflows/ci.yml). The CLI returns an error if reconciliation integrity checks fail rather than silently producing a successful report.

## Scope and limitations

The standalone engine processes one invoice export and one payment export per run and holds data and results in memory. It supports positive same-currency transactions and one explicit invoice reference per payment. FX conversion, refunds, chargebacks, credits, adjustments, and general many-to-many allocations are outside the engine's scope. Overpayments and review candidates require human decisions. Common amounts can produce large candidate sets when customer IDs are absent.


The optional AI layer is a review aid, not a settlement authority. It covers missing-reference cases only, uses heuristic instruction screening rather than a comprehensive prompt-injection defense, and may send sensitive free-text metadata to a configured provider. Evidence validation establishes provenance, not semantic correctness. The current synthetic evaluation is small and informed development; it does not establish production accuracy.
