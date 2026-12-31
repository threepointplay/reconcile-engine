# Reconcile Engine

Reconcile Engine matches invoice and payment exports across repeated imports. A payment may cover part of an invoice, several invoices or one of multiple plausible invoices. The workspace tracks what's outstanding and unapplied by currency, and gives operators the original CSV evidence to review exceptions.

PostgreSQL transactions protect allocations across imports, concurrent reviewers and reversals. Bounded deterministic matching can post eligible explicit references and presents ambiguous cases for review. An optional advisory can rank existing proposals for an operator.

![Sample workspace showing CAD and USD control totals, reconciliation settings and run history](docs/screenshots/v4.1-workspace.png)

[Watch the 103-second workflow demonstration](docs/v4.1-demo.mp4) · [See the verification results](docs/v4.1-verification.md)

The demonstration starts with the Windows launcher and follows synthetic transactions in the containerized workspace.

## Install on Windows

1. Install and start Docker Desktop in Linux containers mode.
2. Download `reconcile-engine-v4.1.1-windows-x64.zip` and its `.sha256` file from GitHub Releases, then extract the entire ZIP. The ZIP also includes checksums for the extracted files.
3. Double-click `ReconcileEngine.exe` and select **Start Application**. The first start downloads the versioned images. Your browser opens when the workspace is ready.
4. Select **Open sample workspace**. The sample includes split payments, overpayments, repeated imports, ambiguous matches and a reversal.

Use **Stop Application** to stop the services and keep your database. The launcher is unsigned. The release includes two batch files as fallback launch and stop options. [GitHub Releases](https://github.com/threepointplay/reconcile-engine/releases) · [Deployment and backup guide](docs/v4-deployment.md)

### Configure AI advisory

Advisory starts **Disabled**. Open **AI Settings** in the Windows launcher, select **Live** and **Groq**, then enter your API key in the masked field. Select **Test Connection** to send a synthetic structured request to `openai/gpt-oss-120b`. Save to apply the settings. The launcher updates the processor if it is running. For a stopped workspace, the settings apply on the next start.

Use **Offline mock** to try the advisory without a provider, or select **Custom** to configure a compatible Chat Completions endpoint and model. The connection test runs from Windows. A custom endpoint used by the application must also be reachable from the processor container. Use **Disabled** to turn off V4 advisory. Live advisory sends candidate features to the selected provider. The launcher stores credentials in the local `.env` beside the executable. Keep that file private. [Advisory data and limits](docs/v4-advisory.md)

The v4.1.1 Windows bundle uses the published v4.1.0 backend and frontend images with an updated processor image that identifies itself to Groq.

### Run from source

With Docker running, start the source build and open the loopback workspace.

```sh
docker compose up --build --wait
```

[Open Reconcile Engine](http://127.0.0.1:8080)

## Reconciliation workflow

1. Create a workspace and import invoices and payments. Preview each CSV, choose column mappings where needed and use the same source namespace for related exports.
2. Run reconciliation. The engine can post eligible explicit references. Open **Exceptions** for current balances and suggestions. Use **View** to inspect a past run.
3. Preview and confirm a proposal with a recorded reason, or build a manual allocation group. Review invoice and payment balances separately.
4. Inspect or reverse allocations from **Audit**. Use **Export current work** in Exceptions for a dated snapshot. **Export workspace** includes balances and history. A run report preserves the original evidence.

**On the source branch**, current work refreshes after posting and reversal. If balances change during review, check the updated records and preview again. Dismissing a saved case leaves financial balances and source issues visible. [Current work, examples and verification](docs/phase-2/README.md)

The workspace supports one-to-one, many-to-one, one-to-many and many-to-many allocations, with partial invoices and residual payments. Imported invoice amounts represent original totals. Exact reimports are deduplicated and a source conflict rejects the batch. [Financial rules and transactions](docs/v4-financial-model.md)

![V4 exception investigation comparing two candidate invoices and showing a simulated abstention](docs/screenshots/v4-exception.png)

## System architecture

```mermaid
flowchart LR
    Launcher["Windows launcher · .NET / WinForms"]
    Browser["Default browser"]
    Launcher -->|"Opens when ready"| Browser
    Launcher -->|"Starts and stops services"| Compose
    Browser -->|"127.0.0.1"| Nginx
    subgraph Compose["Docker Compose"]
        Nginx["Nginx"] -->|"Serves"| UI["Angular workspace"]
        Nginx -->|"Proxies REST"| API["Spring Boot · V4 matcher"]
        API -->|"Imports, balances and audit"| DB[("PostgreSQL · Flyway")]
        API -->|"V3 jobs and advisory"| PY["Python processor"]
        PY -->|"V3 matching and reports"| DUCK["DuckDB"]
    end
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

For v4.1.1, Groq `openai/gpt-oss-120b` returned 10 valid responses and two provider failures across 12 live calls on the same 14-case corpus. Five cases received a recommendation and four were correct, for 80.0% top-1 precision and 57.1% recall. Median call latency was 602 ms. Reported usage was 3,795 input tokens and 2,197 output tokens. [Advisory benchmark](scripts/benchmark_group_advice.py)

Verification passed 107 Python tests in each dependency environment, 43 Java tests with containerized PostgreSQL and the Python processor, eight Angular tests, and four Playwright workflows against each Compose configuration. Release testing also exercised in-place upgrade and the Windows launcher. [V4.1 verification](docs/v4.1-verification.md) · [CI workflow](.github/workflows/ci.yml) · [V3 baseline record](docs/v3-development.md#recorded-verification)

## Limits

Reconcile Engine is a loopback application for trusted operators. Supported imports are mapped CAD and USD CSVs with stable source IDs. Matching uses bounded search, and corrections to source identities or original amounts are handled at the source. Reversals apply to whole allocation groups. [Financial boundaries](docs/v4-financial-model.md) · [Operational limits](docs/v4-deployment.md)
