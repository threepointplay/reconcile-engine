# <img src="frontend/src/clerklet.svg" width="38" alt=""> Clerklet

**Reconciliation made simple.** Free, private invoice and payment reconciliation.

Import CSVs from your invoicing tool and your bank. Check which payments went to which invoices, see what’s still owed and download the results. Ordinary reconciliation stays local. No account is required. Ask Clerklet and usage sharing are off by default.

![Clerklet showing separate payment progress and outstanding invoices for CAD and USD](docs/phase-3-4/sample.png)

[Getting started](docs/clerklet.md) · [Screens and verification](docs/phase-3-4/README.md) · [Deployment, backups and recovery](docs/v4-deployment.md)

### Copyright

Reconcile Engine has evolved into **Clerklet**, a proprietary invoice and payment reconciliation application under active commercial development.

This repository is maintained for technical demonstration and portfolio review. Future product development continues privately.

**Copyright © 2027. All rights reserved.**

Public availability of this repository does not constitute an open-source license. Unauthorized reproduction, modification, redistribution, or commercial use of the proprietary source code is prohibited, except where permitted by applicable law, previously granted licenses, or GitHub's Terms of Service.

Third-party components remain subject to their respective licenses.

## Launch Clerklet

**Windows x64 evaluation build** · Extract the entire standalone ZIP, then double-click **Clerklet.exe**. Keep the small window open and choose **Quit Clerklet** when finished. This unsigned candidate is for local acceptance. [Windows quick start](deploy/standalone/Start%20here.txt) · [Package and verification](docs/standalone/README.md)

**Docker source build** · With Docker Desktop running in Linux containers mode, open a terminal in this folder and run

```sh
docker compose up --build --wait
```

Open [Clerklet](http://127.0.0.1:8080). The initial build needs internet access. Use **Open sample workspace** to explore synthetic transactions. Stop with `docker compose down` and keep the database volume. Back up existing data before upgrades.

The Windows **Docker launcher** in this checkout builds as `Clerklet.exe`. It still requires Docker. No new public package or standalone runtime has been released. [Earlier downloads](https://github.com/threepointplay/reconcile-engine/releases) use the old name and interface. [Earlier demonstration](docs/v4.1-demo.mp4)

## Reconciliation workflow

1. Name a workspace. In **Import**, drop one or both CSVs, check the headings and save the ready files. Use original totals and the same source for repeat imports.
2. Check the automatic reference setting. **Match payments** can apply eligible references immediately. Uncheck the option for review only.
3. In **Review**, compare suggestions or enter your own split. Preview the effect and supply your name and reason before confirming. The receipt shows the remaining balances.
4. Follow the totals to **Balances**. **History** keeps original evidence, decisions and whole-group reversals. Use **Export** for current CSV reports. A report cannot restore a database.

[Financial rules](docs/v4-financial-model.md) · [Current work](docs/phase-2/current-work.md) · [Clerklet changes](docs/phase-3-4/design.md)

<details>
<summary>Optional Ask Clerklet settings</summary>

In the [standalone Windows evaluation](docs/standalone/rc2.md), choose **Menu → Settings → Set up Ask Clerklet**. Choose a provider only after reading the disclosure. Windows protects the saved key. **Off** removes it. The remaining instructions describe the Docker launcher.

Advisory starts **Disabled**. Open **AI Settings** in the Windows launcher, select **Live** and **Groq**, then enter your API key in the masked field. Select **Test Connection** to send a synthetic structured request to `openai/gpt-oss-120b`. Save to apply the settings. The launcher updates the processor if it is running. For a stopped workspace, the settings apply on the next start.

Use **Offline mock** to try the advisory without a provider, or select **Custom** to configure a compatible Chat Completions endpoint and model. The connection test runs from Windows. A custom endpoint used by the application must also be reachable from the processor container. Use **Disabled** to turn off V4 advisory. Live advisory sends candidate features to the selected provider. The launcher stores credentials in the local `.env` beside the executable. Keep that file private. [Advisory data and limits](docs/v4-advisory.md)

</details>

## Docker architecture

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

V3 runs, reports and audit records remain accessible through **History → Earlier runs (V3)** or **Help**. Flyway adds V4 workspaces beside the existing run data. The standalone DuckDB CLI remains available. [V3 engine and CLI](docs/reconciliation-engine.md) · [Deployment and migration](docs/v4-deployment.md)

### Standalone CLI

With Python 3.12 or later, install the package in a virtual environment and run the bundled sample from the repository root.

```sh
python -m pip install .
reconcile run --invoices examples/invoices.csv --payments examples/payments.csv --output reports/demo
```

Open `reports/demo/report.html` or inspect the CSV tables in the same directory. [CLI setup](docs/v3-development.md)

## Historical V4.1 measurements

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

Clerklet is a loopback application for trusted operators. Supported imports are mapped CAD and USD CSVs with stable source IDs. Matching uses bounded search, and corrections to source identities or original amounts are handled at the source. Reversals apply to whole allocation groups. [Financial boundaries](docs/v4-financial-model.md) · [Operational limits](docs/v4-deployment.md)
