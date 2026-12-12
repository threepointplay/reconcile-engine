# Reconcile Engine

**A full-stack application for invoice and payment reconciliation, exception investigation, and financial review.**

Import two CSV exports, see which payments reconcile, and investigate the rest against their source records. The workspace tracks asynchronous runs, preserves the original reports, and records review decisions and authorized exact settlements with an audit trail.

An Angular and TypeScript workspace calls a Java 21 and Spring Boot REST API backed by PostgreSQL. A Python and DuckDB service performs reconciliation and can rank eligible invoices through a **Chat Completions-compatible LLM API** with configurable local or hosted endpoints. Docker Compose runs the services behind Nginx. **LLM recommendations inform the operator. Financial rules and explicit operator commands authorize allocations.** [LLM client](src/reconcile_engine/ai_provider.py) · [System architecture](#system-architecture)

## Project highlights

- **134 distinct automated tests passed** across Python, Java, Angular, and Playwright. Hosted CI built the images, started the Compose stack, and passed the browser workflows at `4d89f02`. [Verification details](docs/v3-development.md#recorded-verification) · [GitHub Actions run](https://github.com/threepointplay/reconcile-engine/actions/runs/48919092454)
- **Exact minor-unit accounting** with SQL conservation checks, durable job leases, and PostgreSQL transactions that roll back competing allocation attempts.
- **45,000 synthetic records in 4.213 seconds** in the historical standalone benchmark. The measurement covers CSV ingestion and in-memory reconciliation and excludes report writing and LLM calls. [Benchmark method and results](docs/reconciliation-engine.md#performance)
- **Five recommendation approaches evaluated** on a synthetic development corpus, including a historical live Ollama and Llama 3 experiment. [Comparative results](#llm-integration-and-evaluation)

## The workspace

![Reconciliation overview showing currency controls, review allocations, exception categories, and recent runs](docs/v3-overview.png)

*Financial overview with synthetic data. The USD row separates the original engine confirmations from the USD 77.00 review allocation and shows the current confirmed and unresolved balances.*

![Exception investigation showing the original CSV record, allocation and workflow status, and two eligible invoices](docs/v3-investigation.png)

*Exception investigation. The operator can compare source fields, eligible invoices, date distances, and review state for an unresolved payment.*

[Import and run history](docs/workspace-tour.md#import-and-run-history) · [Review and audit history](docs/workspace-tour.md#review-and-audit-history)

## Run the application

Install Docker with the Compose v2 plugin, start the Docker engine, and run this command from the repository root.

```bash
docker compose up --build
```

1. Open [the workspace](http://127.0.0.1:8080) and choose **Import files**.
2. Upload the synthetic [invoice export](examples/invoices.csv) and [payment export](examples/payments.csv), then select **Start reconciliation**.
3. Open **Exceptions** and search for `DEMO-P11` to compare two eligible invoices. Search for `DEMO-P16` to see a payment with one candidate. An exact settlement requires a selected candidate, a reason, and explicit operator authorization.
4. Open **Audit log** to see the decisions. **Summary** shows current balances and offers the original engine exports.

The same origin serves the API and [Swagger UI](http://127.0.0.1:8080/swagger-ui/index.html). Use [.env.example](.env.example) to override `RECONCILE_PORT` or set a local database password. [Development instructions](docs/v3-development.md)

For optional LLM review, set `RECONCILE_AI_ENDPOINT` to a Chat Completions-compatible URL, set `RECONCILE_AI_MODEL`, and supply `RECONCILE_AI_API_KEY` for hosted HTTPS inference. Select **Request AI recommendations** during import. The adapter also supports loopback HTTP when the provider is reachable from the Python processor on loopback. [Provider configuration and container networking](docs/v3-development.md#compose)

## System architecture

```mermaid
flowchart LR
    UI["Angular workspace"] -->|REST via Nginx| API
    subgraph TX["Transactional application"]
        API["Spring Boot REST API<br/>Runs, financial review, audit"]
        Worker["Spring Boot job worker"]
        DB[("PostgreSQL<br/>Jobs and financial state")]
        API -->|Inputs and decisions| DB
        Worker -->|Leases and publication| DB
    end

    subgraph ANALYTICS["Analytical processing"]
        Processor["Python service"]
        DuckDB["DuckDB<br/>Reconciliation and checks"]
        Processor --> DuckDB
    end

    Worker -->|Private HTTP v1| Processor
    Processor -. Chat Completions .-> LLM["Optional LLM endpoint"]
```

Python computes matches, exceptions, candidate evidence, and report artifacts. Java checks the response and publishes the original snapshot, evidence, artifacts, and completion event in one PostgreSQL transaction. Current application balances combine original confirmations with committed review settlements. The original downloads preserve what the engine recorded at processing time. [Architecture and financial authority](docs/v3-architecture.md) · [Processing contract](docs/v3-processor-contract.md)

## Engineering highlights

| Area | Implementation |
| --- | --- |
| Transactional REST API | Spring Boot accepts idempotent imports and serves run, review, and audit endpoints. Jackson requires integer JSON tokens for command versions and candidate source rows before a review reaches the database. [REST controller](backend/src/main/java/io/reconcile/workspace/api/WorkspaceController.java) · [Command deserialization](backend/src/main/java/io/reconcile/workspace/api/ApiJsonConfiguration.java) |
| Durable reconciliation jobs | Workers claim jobs with `FOR UPDATE SKIP LOCKED`. Expiring leases allow recovery, and a lease-token check prevents stale workers from publishing after a newer claim. Processing can repeat. One accepted publication commits the run snapshot and audit event. [Job queue](backend/src/main/java/io/reconcile/workspace/processing/JobQueue.java) · [Result publisher](backend/src/main/java/io/reconcile/workspace/processing/ResultPublisher.java) |
| Candidate evidence across languages | The Java validator reads the original CSV bytes to check identity, normalized customer, currency, exact amount, dates, and original invoice availability before persisting candidate evidence. [Source records](backend/src/main/java/io/reconcile/workspace/processing/CandidateSources.java) · [Result validator](backend/src/main/java/io/reconcile/workspace/processing/ResultValidator.java) · [Python service](src/reconcile_engine/processor.py) |
| Concurrent financial review | A review transaction locks the exception and checks its version. Run-scoped unique constraints prevent a payment or invoice from being allocated twice, and foreign keys bind the allocation to its original candidate and decision. [Review service](backend/src/main/java/io/reconcile/workspace/review/ReviewService.java) · [Flyway review schema](backend/src/main/resources/db/migration/V2__review_and_audit.sql) |
| DuckDB reconciliation | SQL identifies duplicate and conflicting rows, aggregates eligible payments by invoice, and quarantines overpaid groups. Contradictory supplied customer IDs create a `customer_mismatch` exception before grouping. Independent SQL checks enforce monetary conservation and record coverage. [Engine](src/reconcile_engine/engine.py) · [Payment routing](src/reconcile_engine/queries/routes.sql) · [Integrity checks](src/reconcile_engine/queries/checks.sql) |
| Angular investigation | The typed API client and reactive run state drive the queue, detail views, and review history. Filters distinguish the original engine outcome, review allocation, and workflow state. [API client](frontend/src/app/shared/api.ts) · [Run state](frontend/src/app/runs/run-context.ts) · [Investigation view](frontend/src/app/review/investigation.ts) |
| LLM API integration | A provider abstraction sends strict JSON Schema through a Chat Completions-compatible HTTP client. The review pipeline constructs the prompt, applies heuristic prompt-injection screening to source text, validates responses against source-backed evidence, and records rankings or abstentions. Provider failures leave deterministic results available. [Provider and HTTP adapter](src/reconcile_engine/ai_provider.py) · [Prompt and response validation](src/reconcile_engine/ai_review.py) |

[Implementation guide with direct source and test links](docs/implementation.md)

## LLM integration and evaluation

Requests use case-local candidate aliases and selected evidence. Advisory diagnostics record abstention or failure reasons, model identifiers, latency, and token usage when available. The benchmark estimates API fees from metered tokens and supplied prices. [Review diagnostics](src/reconcile_engine/ai_review.py) · [Benchmark harness](scripts/benchmark_ai_review.py)

| Historical standalone method | Decision accuracy | Precision | Recall |
| --- | ---: | ---: | ---: |
| Deterministic unique candidate | 33.3% | 33.3% | 8.3% |
| Fuzzy text | 44.4% | **75.0%** | 25.0% |
| Character trigram vectors | 55.6% | 66.7% | 50.0% |
| Dense embeddings from Llama 3 | 44.4% | 50.0% | 33.3% |
| LLM ranking with Llama 3 | **61.1%** | 66.7% | **66.7%** |

On 18 synthetic cases, live standalone Llama 3 ranking recovered 8 of 12 labelled matches, made four false recommendations, and had a median latency of 9.95 seconds per case. The corpus informed prompt development, so these results describe an exploratory evaluation. V3 testing verified AI-disabled and unavailable-provider operation. Successful live structured inference through V3 remains unverified. [Methodology, latency, safeguards, and reproduction](docs/llm-evaluation.md)

## Standalone CLI

The CLI runs the same reconciliation engine with Python 3.12 or later. Set it up from the repository root.

```bash
python -m venv .venv
source .venv/bin/activate
# Windows PowerShell uses .\.venv\Scripts\Activate.ps1
python -m pip install .
reconcile run --invoices examples/invoices.csv --payments examples/payments.csv --output reports/demo
```

Open `reports/demo/report.html`. The demo imports 18 invoice rows and 23 payment rows and produces five confirmed links, three fully settled invoices, one partially settled invoice, and one overpaid group. The export includes six original CSV tables and the HTML report. Use `reconcile run --help` for options including the candidate date window and standalone LLM review. [Input and output contracts](docs/reconciliation-engine.md) · [CLI setup and development](docs/v3-development.md)

![Standalone HTML report showing reconciliation counts, currency control totals, and sample invoice balances](examples/report-preview.png)

## Scope

Reconcile Engine is a local, single-workspace application for trusted operators. Financial authority is scoped to one run and review allocations require a full, exact settlement. Cross-run posting, general-ledger integration, generalized many-to-many allocation, refunds, reversals, credits, and FX processing are outside scope. The local trust model uses operator-entered actor IDs and provides no production authentication or authorization guarantees. [Financial and operational boundaries](docs/v3-architecture.md#scope)
