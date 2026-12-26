# V3 implementation guide

Reconcile Engine splits financial workflow and analytical processing across Spring Boot and Python. The workspace follows a run from CSV submission through result publication, investigation, and any authorized operator settlement. [System diagram](../README.md#system-architecture) · [Architecture and ownership](v3-architecture.md)

## Java backend and REST API

| Source | What to inspect |
| --- | --- |
| [Application entry point](../backend/src/main/java/io/reconcile/workspace/WorkspaceApplication.java) · [REST controller](../backend/src/main/java/io/reconcile/workspace/api/WorkspaceController.java) | Spring Boot startup, worker scheduling, and endpoints for imports, results, investigation, review, and audit. |
| [API models](../backend/src/main/java/io/reconcile/workspace/api/ApiModels.java) · [JSON configuration](../backend/src/main/java/io/reconcile/workspace/api/ApiJsonConfiguration.java) | Command and response types. Integer JSON tokens are required for command versions and source rows, so fractional identifiers cannot be coerced into valid commands. |
| [Run submission](../backend/src/main/java/io/reconcile/workspace/runs/RunSubmission.java) · [Run queries](../backend/src/main/java/io/reconcile/workspace/runs/RunQueries.java) | Idempotent admission stores the inputs, job, and audit event together. Read queries combine the original controls with committed resolution deltas for the current balance. |
| [Exception queries](../backend/src/main/java/io/reconcile/workspace/review/ExceptionQueries.java) | Run-scoped investigation reads expose original category, current allocation, and review state. These dimensions can be filtered independently. |

## PostgreSQL schema and financial transactions

| Source | What to inspect |
| --- | --- |
| [V1 workspace migration](../backend/src/main/resources/db/migration/V1__workspace.sql) | Flyway creates run inputs, leased jobs, immutable result snapshots, downloadable reports, and indexed candidate evidence. |
| [V2 review and audit migration](../backend/src/main/resources/db/migration/V2__review_and_audit.sql) | Run-scoped uniqueness prevents reuse of a payment or invoice. Composite foreign keys bind the allocation to the recorded candidate, exact amount and currency, and its financial decision. |
| [Review service](../backend/src/main/java/io/reconcile/workspace/review/ReviewService.java) · [Audit writer](../backend/src/main/java/io/reconcile/workspace/persistence/AuditLog.java) | Exception locking, idempotency keys, version checks, and explicit settlement authorization. Decision, resolution, and audit writes share the transaction. |

## Durable processing and the cross-language contract

| Source | What to inspect |
| --- | --- |
| [Job queue](../backend/src/main/java/io/reconcile/workspace/processing/JobQueue.java) · [Worker dispatcher](../backend/src/main/java/io/reconcile/workspace/processing/JobWorker.java) | Bounded dispatch, row-lock claims, database-timed leases, and recovery after expiration or retryable failure. Processing can repeat after an interrupted attempt. |
| [Processor client](../backend/src/main/java/io/reconcile/workspace/processing/ProcessorClient.java) · [Transport models](../backend/src/main/java/io/reconcile/workspace/processing/ProcessingContract.java) · [Wire contract](v3-processor-contract.md) | Private HTTP v1 sends source bytes and stable run/job IDs. The client bounds responses and classifies failures for the queue. |
| [Result validation](../backend/src/main/java/io/reconcile/workspace/processing/ResultValidator.java) · [Candidate source checks](../backend/src/main/java/io/reconcile/workspace/processing/CandidateSources.java) | Java checks the result envelope, per-currency accounting identities, and artifact digests. It independently checks candidate eligibility against the stored CSV records, including customer, amount, calendar dates, and full outstanding balance. |
| [Transactional result publisher](../backend/src/main/java/io/reconcile/workspace/processing/ResultPublisher.java) | The transaction requires the active lease token and locks the job through commit. A stale worker cannot finalize a job claimed by another worker. Snapshot, evidence, reports, and completion event commit together. |

## Python processor and DuckDB algorithms

| Source | What to inspect |
| --- | --- |
| [Python HTTP processor](../src/reconcile_engine/processor.py) · [Standalone CLI](../src/reconcile_engine/cli.py) | Two entry points share reconciliation and reporting. The processor verifies source fingerprints and returns the generated evidence and artifacts to Java. |
| [Ingestion](../src/reconcile_engine/ingestion.py) · [Normalization](../src/reconcile_engine/normalization.py) · [Engine](../src/reconcile_engine/engine.py) | Physical CSV row provenance, Unicode-normalized identifiers, exact minor units, and orchestration of the SQL pipeline. |
| [Identifiers](../src/reconcile_engine/queries/identifiers.sql) · [Routes](../src/reconcile_engine/queries/routes.sql) · [Settlements](../src/reconcile_engine/queries/settlements.sql) · [Outcomes](../src/reconcile_engine/queries/outcomes.sql) | Window-based duplicate classification, customer and currency checks before grouping, invoice balance aggregation, and explicit-reference settlement outcomes. |
| [Candidates](../src/reconcile_engine/queries/candidates.sql) · [Financial controls](../src/reconcile_engine/queries/audit.sql) · [Independent checks](../src/reconcile_engine/queries/checks.sql) | Candidate selection is limited to eligible missing-reference payments and unmatched invoices. Independent SQL verifies record coverage, monetary conservation, and invoice balances. |
| [Report queries](../src/reconcile_engine/queries/reports.sql) · [Report writer](../src/reconcile_engine/reporting.py) · [Deterministic benchmark](../scripts/benchmark.py) | Original CSV and Jinja2 HTML outputs with source provenance, plus standalone timing and query-plan inspection. |

[Detailed reconciliation and SQL notes](reconciliation-engine.md)

## Chat Completions LLM integration and evaluation

| Source | What to inspect |
| --- | --- |
| [Provider protocol and Chat Completions adapter](../src/reconcile_engine/ai_provider.py) | The `ReviewProvider` protocol allows alternative providers. The Python HTTP adapter supports configurable loopback HTTP and hosted HTTPS endpoints, sends strict JSON Schema, bounds requests, and reads model and token metadata when the provider returns it. |
| [Prompt, heuristic screening, and evidence validation](../src/reconcile_engine/ai_review.py) | Builds case-local candidate aliases and a prompt from selected source evidence. It screens instruction-like text, validates structured rank or abstain responses, and resolves the cited evidence against the eligible source records. |
| [Processor integration](../src/reconcile_engine/processor.py) · [Advisory diagnostics](../src/reconcile_engine/ai_review.py) | Runs model review after reconciliation. Provider errors become unavailable advisory entries while deterministic artifacts can still publish. Advisory rows record reason, prompt version, model metadata, latency, and token usage when available. The review transaction authorizes settlement from deterministic candidate evidence and an explicit operator command. |
| [Comparative benchmark](../scripts/benchmark_ai_review.py) · [Measured results](llm-evaluation.md#historical-measured-benchmark-results) | Compares deterministic unique, fuzzy text, character trigram vectors, dense embeddings, and LLM ranking. It measures ranking outcomes, latency, API calls, token usage, and estimated fees from supplied prices. The historical live results used standalone Ollama and Llama 3. |

[Endpoint configuration, safeguards, and reproduction](llm-evaluation.md)

## Angular and TypeScript workspace

| Source | What to inspect |
| --- | --- |
| [Routes](../frontend/src/app/routes.ts) · [API client](../frontend/src/app/shared/api.ts) · [Run context](../frontend/src/app/runs/run-context.ts) | Typed API requests, route-scoped run data, job polling, and evidence refresh. |
| [Import form](../frontend/src/app/runs/import-run.ts) · [Run history](../frontend/src/app/runs/history.ts) · [Financial controls](../frontend/src/app/runs/control-table.ts) | CSV submission, status filtering, and per-currency controls. |
| [Exception queue](../frontend/src/app/review/investigation.ts) · [Review form](../frontend/src/app/review/exception-case.ts) · [Audit view](../frontend/src/app/runs/audit.ts) | Evidence inspection, allocation authorization, stale-review recovery, and audit history. |

## Integration and browser tests

| Source | What to inspect |
| --- | --- |
| [Java integration suite](../backend/src/test/java/io/reconcile/workspace/WorkspaceIntegrationTest.java) | PostgreSQL and Python integration, malformed command rejection, candidate validation, lease fencing, publication rollback, and concurrent allocation or review conflicts. |
| [Python processor tests](../tests/test_processor.py) · [Engine tests](../tests/test_engine.py) · [LLM provider tests](../tests/test_ai_provider.py) · [Evidence validation tests](../tests/test_ai_review.py) | CLI parity, financial controls, customer contradictions, provider failure, and structured response handling. |
| [Angular review test](../frontend/src/app/review/exception-case.spec.ts) · [Playwright workflows](../frontend/e2e/workspace.spec.ts) | Review form behavior and end-to-end import, stale review, exact settlement, invoice allocation status, audit, and original report downloads. |

## Docker and CI

| Source | What to inspect |
| --- | --- |
| [Compose services](../compose.yaml) · [Nginx routing](../frontend/nginx.conf) | Health-gated startup, PostgreSQL volume, private processor routing, and a single loopback browser origin. |
| [Java image](../backend/Dockerfile) · [Python image](../deploy/processor.Dockerfile) · [Angular/Nginx image](../frontend/Dockerfile) | Service-specific image builds and production runtime entry points. |
| [GitHub Actions workflow](../.github/workflows/ci.yml) · [Verified V3 run](https://github.com/threepointplay/reconcile-engine/actions/runs/48919092454) | Checks Python in two dependency environments, tests the Java/PostgreSQL/Python boundary, builds Angular, and runs browser workflows against the built Compose services. |
