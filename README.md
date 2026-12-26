# Reconcile Engine V4

Reconcile invoice and payment exports across repeated imports. Review exceptions against the original CSVs, approve split allocations and reverse incorrect settlements with a reason. Per-currency controls show what is outstanding, unapplied and allocated.

## Run the application

Start Docker and run the application from the source repository.

```sh
docker compose up --build --wait
```

Select **Open sample workspace**. The synthetic sample demonstrates split and combined payments, a many-to-many allocation, an overpayment, a repeated import, an ambiguous case and a reversal. It runs with advisory disabled. [Open Reconcile Engine](http://127.0.0.1:8080)

### Release downloads

The versioned bundle contains a Compose file that pulls prebuilt images from GitHub Container Registry. After the release is published, download and extract `reconcile-engine-v4.0.0.zip`, then run these commands from the extracted directory. Docker with Compose v2 is the runtime prerequisite. [GitHub releases](https://github.com/threepointplay/reconcile-engine/releases) · [Deployment and backup guide](docs/v4-deployment.md)

```sh
docker compose pull
docker compose up --wait
```

## Reconciliation workflow

1. Create a workspace and import invoices and payments. Preview each CSV, choose column mappings where needed and use the same source namespace for related exports.
2. Run reconciliation. The engine can post eligible explicit references. Compare amount- and date-based candidates in the exception queue.
3. Preview and confirm a proposal with a recorded reason, or build a manual allocation group. Review invoice and payment balances separately.
4. Import the next batch, inspect or reverse prior allocations from **Audit**, and export current balances and history.

![V4 workspace overview showing CAD and USD control totals, reconciliation settings and run history](docs/screenshots/v4-overview.png)

The workspace supports one-to-one, many-to-one, one-to-many and many-to-many allocations, with partial invoices and residual payments. Imported invoice amounts represent original totals. Exact reimports are deduplicated and a source conflict rejects the batch. [Financial rules and transactions](docs/v4-financial-model.md)

![V4 exception investigation comparing two candidate invoices and showing a simulated abstention](docs/screenshots/v4-exception.png)

## System architecture

```mermaid
flowchart LR
    UI["Angular workspace"] -->|"REST via Nginx"| API["Spring Boot and Java 21"]
    API -->|"Imports, balances, decisions"| DB[("PostgreSQL and Flyway")]
    API -->|"Legacy jobs and optional advisory"| PY["Python processor"]
    PY -->|"V3 reports and controls"| DUCK["DuckDB"]
    PY -. "Opt-in candidate ranking" .-> LLM["Structured Chat Completions"]
```

- **Exact posting.** Positive minor-unit allocation edges, database constraints, a workspace transaction lock, revision checks and independent conservation totals protect competing changes. Reversals keep the original evidence. [Allocation service](backend/src/main/java/io/reconcile/workspace/finance/AllocationService.java) · [PostgreSQL tests](backend/src/test/java/io/reconcile/workspace/WorkspaceIntegrationTest.java)
- **Bounded matching.** The matcher prioritizes explicit references and groups other candidates by source, customer and currency. Small subset searches abstain when limits or ambiguity warrant review. [Matching strategy](docs/v4-matching.md) · [Matcher tests](backend/src/test/java/io/reconcile/workspace/finance/WorkspaceMatcherTest.java)
- **Optional advisory.** The provider sees case-local aliases and validated proposal features. The operator reviews the source evidence and authorizes posting. The offline mock is visibly labelled. [Advisory and evaluation](docs/v4-advisory.md) · [Browser tests](frontend/e2e/persistent-workspace.spec.ts)

V3 runs, reports and audit records remain accessible under **V3 overview** and **Run history**. Flyway adds V4 workspaces beside the existing run data. The standalone DuckDB CLI remains available. [V3 engine and CLI](docs/reconciliation-engine.md) · [Deployment and migration](docs/v4-deployment.md)

### Standalone CLI

With Python 3.12 or later, install the package in a virtual environment and run the bundled sample from the repository root.

```sh
python -m pip install .
reconcile run --invoices examples/invoices.csv --payments examples/payments.csv --output reports/demo
```

Open `reports/demo/report.html` or inspect the CSV tables in the same directory. [CLI setup](docs/v3-development.md)

## Measured results

Local Windows measurements against Java 21 and PostgreSQL 17.9. Each row is the median of three API runs after a warm-up. Import time includes CSV parsing and database writes. Reconciliation includes matching, posting and a run snapshot. [Methodology](docs/v4-matching.md) · [Benchmark script](scripts/benchmark_workspace.py)

| Input records | Import | Reconciliation | Automatic allocation edges |
| ---: | ---: | ---: | ---: |
| 284 | 0.207 s | 0.237 s | 80 |
| 1,324 | 0.534 s | 0.573 s | 400 |
| 5,224 | 1.798 s | 2.010 s | 666 |

The largest run reached the configured 500-group automatic posting limit. Additional proposals remained available for review.

| Advisory method on 14 synthetic cases | Top-1 precision | Recall | Incorrect recommendations | Abstentions |
| --- | ---: | ---: | ---: | ---: |
| First candidate | 41.7% | 71.4% | 7 (50.0%) | 2 |
| Unique candidate | 57.1% | 57.1% | 3 (21.4%) | 7 |
| Offline mock | 66.7% | 57.1% | 2 (14.3%) | 8 |
| Local Llama 3 live | — | 0.0% | 0 (0.0%) | 13 |

The live provider produced 11 valid structured abstentions and one failed response. Two cases had no eligible proposals. Median inference latency was 6.94 seconds across provider calls. [Corpus and evaluation method](docs/v4-advisory.md)

The local suite passed 107 Python tests in both dependency environments, 43 Java tests with PostgreSQL, eight Angular tests and four Playwright workflows through Nginx. The V3 baseline recorded 96, 31, five and two respectively. The V4 release Compose file and GitHub workflows passed static validation. Container startup remains pending on a Docker host. [Verification workflow](.github/workflows/ci.yml) · [V3 baseline record](docs/v3-development.md#recorded-verification)

## Limits

Reconcile Engine is a loopback application for trusted operators. Supported imports are mapped CAD and USD CSVs with stable source IDs. Matching uses bounded search, and corrections to source identities or original amounts are handled at the source. Reversals apply to whole allocation groups. [Financial boundaries](docs/v4-financial-model.md) · [Operational limits](docs/v4-deployment.md)
