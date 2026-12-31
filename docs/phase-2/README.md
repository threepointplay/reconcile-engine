# Phase 2 verification and manual acceptance

31 December 2026 · Source build on Windows x64 · Baseline `0b7441e1`

[Condition definitions, regression matrix and API](current-work.md) · [Financial model](../v4-financial-model.md) · [Matching](../v4-matching.md)

## What changed

**Exceptions** opens current work. The **View** selector opens a read-only run with its recorded decisions. The original report is still available in Overview. Refreshing cannot apply a reference. Use **Run reconciliation** only when you intend to create a run and, if selected, apply eligible references.

The current view uses committed balances and evidence under one PostgreSQL snapshot. A suggestion can guide manual entry even before the first run. Only a corresponding open saved proposal supports direct confirmation. Dismissing a case ends its saved review. Rejections and reversals retain automatic posting protection. A manual posting records its own operator and reason and can cite a source case. It creates no review decision.

## Before and after

The baseline column summarizes the Phase 1 audit. The last column records results from synthetic Phase 2 checks. Amounts here are CAD.

| Finding | Baseline | Verified outcome |
|---|---|---|
| F1 | Fully applied 80 still appeared open | A manual 20 then 60 removed the payment from current work. Both manual entries retained the case origin. No review was added. Retrying the interrupted second response produced exactly two postings in total. |
| F2 | Reversal after an empty run left an empty queue | Reversing the second posting restored 60 on each side immediately. Reversing a confirmation also restored the full group while history retained Confirmed. |
| F3 | Confirming 40 hid the other 60 | The 60 pair remained visible. A second run was unnecessary. |
| F4 | Partial amounts stayed at run values. A 15 payment against 10 left invisible cash | Current work showed 40 remaining on both records after applying 20 of 60. A separate automatic 10 posting showed 5 unapplied, independently of a rejected batch. |
| F5 | Settled rows filled the first lookup page | After 25 closed invoices, the browser found 26 positive invoices, chose N60 on page two and retained it while searching for N35. A database test also checked partial N35 and a third page. |
| F6 | Empty workspace offered a run and allocated payments offered another allocation | Empty workspace gave import guidance. A direct empty run failed. Closed payment detail retained history access without allocation. |
| F7 | An obsolete confirmation stayed visible after a conflict | A second operator applied 5 twice. Proposal and manual confirmations retired on their respective conflicts. Current cash changed from 80 to 75 to 70. The draft 20 and evidence survived. A new preview and commit left 50. |

### Captured group workflow

A separate browser walkthrough used two invoices and payments, 40 and 60, with one customer and no references. Each row links to a capture from the running application. Both original totals were 100.00.

| Checkpoint | Allocated | Unapplied | Outstanding | Current groups | Recorded decisions |
|---|---:|---:|---:|---:|---:|
| [Preview of 40](subset-before.png) | 0.00 | 100.00 | 100.00 | 1 | 0 |
| [Confirm 40](subset-after.png) | 40.00 | 60.00 | 60.00 | 1 | 1 |
| [Manually apply 20](partial.png) | 60.00 | 40.00 | 40.00 | 1 | 1 |
| [Manually apply remaining 40](full.png) | 100.00 | 0.00 | 0.00 | 0 | 1 |

## Executed checks

Local PostgreSQL 17.9 with SCRAM, separate application and test databases, Java 21, Python 3.12 with Waitress, Node 24, production Angular assets, Nginx and headless Microsoft Edge. All services used loopback and synthetic records. No live advisory provider was used.

| Final suite | Passed | Failed | Skipped |
|---|---:|---:|---:|
| Python `pytest -q` | 107 | 0 | 0 |
| Java `mvn -o verify` with PostgreSQL and the local processor | 48 | 0 | 0 |
| Angular `npm test` | 9 | 0 | 0 |
| Playwright `npm run e2e -- --workers=1` including V3 | 8 | 0 | 0 |
| **Total** | **172** | **0** | **0** |

- Production build, Spotless, ESLint, Prettier and Git whitespace checks passed. An initial new browser assertion matched both a filter option and a status. The corrected assertion targets the status cell. A first formatting check flagged the updated table template, which was formatted before the passing run.
- [PostgreSQL tests](../../backend/src/test/java/io/reconcile/workspace/WorkspaceIntegrationTest.java) cover controls, cross-currency isolation, final and partial postings, independent edits, source evidence, replay, invalid origins, concurrency, migration, review, reversal and paging. [Matcher tests](../../backend/src/test/java/io/reconcile/workspace/finance/WorkspaceMatcherTest.java) cover candidate limits and financial invariants. [Browser regressions](../../frontend/e2e/current-work.spec.ts) exercise F1–F7 through the production app. Browser fixtures use API setup and independent competing writes. The existing suite exercises mapped imports through the interface.
- In a separate boundary check, three accepted batches supplied 20,001 one-cent payments. The run reported its record limit. Current work returned one unassessed group with all 20,001 records, zero allocated and 20,001 cents unapplied. This checks correctness only.
- Stopped Spring, used fast PostgreSQL shutdown and restarted both on the same data. Flyway reopened schema 6. Compared 12 workspace JSONL downloads and 15 historical run reports by SHA-256. All matched. Current JSON snapshots matched after excluding only `asOf`. All 13 currency controls were valid. A new Edge session verified an import conflict, 255.00 outstanding, positive-balance navigation and the downloaded current snapshot after restart.
- Both Compose files passed `config --quiet` with the example environment. The sandboxed client warned about Docker config access. The Docker Desktop Linux daemon pipe was absent even outside the sandbox. Container startup and persistence remain unverified.

## Manual acceptance

Use a disposable workspace. Keep unrelated data and live advisory credentials out of these checks.

1. Open an empty workspace. Follow the import link. Import invoice IDs I40 and I60 for Cedar, dated 2026-10-01, with CAD 40 and 60. Import payments P40 and P60 for the same customer and amounts on 2026-10-05 with blank invoice references. Use the same source for both files. Check current work before running. No money should move.
2. Run reconciliation. Save the run report from Overview. Open the ambiguous group. Enter manual allocation and check that no alternative was guessed. Return to Exceptions. Preview the 40 pair and verify both controls remain unchanged until confirmation. Supply an operator and reason and confirm.
3. Reproduce the last three rows of the captured workflow. Check the manual editor preselects the sole pair and permits edits. Compare the success receipt with payment and invoice history. Check one proposal decision and two independent manual entries. Download the original report again and compare its bytes.
4. Run again with all balances zero. Reverse the last manual group in Audit. Check the restored 40 on both records without rerunning. Select the empty run in View and verify it remains empty. Return to current work.
5. In a new workspace use a 15 payment referencing a 10 invoice. Run with automatic references enabled. Check the 5 excess. Submit a conflicting invoice amount using **Record rejected batch**. Verify the rejected file remains visible independently of later allocations. Reverse the automatic group and run again. Check it requires review.
6. Open a fresh 80 pair in two browser sessions. Preview a saved proposal in one and commit 5 manually in the other. Attempt the first confirmation. Verify the old button disappears, 75 remains, and operator evidence survives. Repeat with a manual draft. Confirm only after a fresh preview. Use the [browser fixtures](../../frontend/e2e/current-work.spec.ts) for exact lookup and interrupted-response steps.
7. Before deployment, repeat on the intended Docker host with a disposable database. Restart the stack with its volume intact, compare reports and balances, and verify V3 history. Do not point this test at a customer database.

## Boundaries

This is source verification. No public package, clean-machine test, container launch, live advisory test, user study or in-flight database crash test was performed. The snapshot reads the workspace and returns the complete condition list. Large-history latency and browser rendering at scale were not benchmarked. Matcher limits still apply. Rejected batches have no authorized clearance workflow and remain visible. The new receipt and draft handoff are in memory. Reloading preserves committed records and clears unsaved typing. These changes do not add a second ledger, a service, telemetry or a new network dependency.
