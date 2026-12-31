# Clerklet · Phase 3–4 verification

31 December 2026 · Windows x64 source build · Phase 2 baseline `d9e33a98`

[Interaction design](design.md) · [Customer guide](../clerklet.md) · [Phase 2 contract](../phase-2/current-work.md) · [Browser fixtures](../../frontend/e2e/clerklet.spec.ts)

## What changed for someone doing the work

In the mapped Maple example, the operator selected two files, mapped five headings and applied CAD 80 to INV-41. The receipt showed zero remaining on both records, the queue cleared and export was available immediately. A separate partial receipt showed CAD 10.75 still available. Neither path required reconstructing a known pair.

| Task | Phase 1 clicks | Clerklet clicks | Additional Clerklet input |
| --- | ---: | ---: | --- |
| Create workspace to first matching result with standard headings | 8 | 3 | Workspace name and two files |
| Same with mapped invoice | 9 | 3 | Also five column selections |
| Mapped path through manual posting | 13 | 6 | Also operator and reason. No repeated payment, invoice or amount entry |
| Mapped path through seeing the financial result | 15 | 6 | Receipt and refreshed queue on the same screen |
| Open the next workspace from the directory | 1 | 1 | Select the workspace by name |
| Reverse a group from the receipt screen | 4 | 4 | Supply a reason and verify or enter the operator. Check the numerical impact before confirming |

Counts follow the Phase 1 audit convention at 1366 × 768 in headless Edge. Count explicit button, link and disclosure clicks. File assignments, dropdown selections, field fills and native picker interactions are separate. The six clicks were Start reconciliation, Import both files, Match payments, Enter manual allocation, Preview balances and Confirm allocation group. That is **16 scripted interactions** including three text fields, two file assignments and five selections. Confirmation is still explicit. The standard path used the Oak fixture. The reversal count covers History, expand, Reverse allocation and Confirm reversal, excluding detours to inspect other screens.

Recovery was tested separately. After a competing edit, the old confirmation disappeared. In the manual case the operator previewed again and confirmed, two additional clicks with amount and evidence retained. In the interrupted-response scenario one unchanged retry returned the committed result. On a bad paired payment file the operator imported the valid invoice, replaced the payment file and clicked Import payments. These measurements exclude typing time, scrolling, native picker clicks and wait time. The five-minute target requires independent trials.

## Screen index

Full-page captures use synthetic records. The visible viewport was 1366 × 768 except for narrow reflow at 683 × 768 and the partial receipt at 1024 × 700.

| State | Captures |
| --- | --- |
| Getting started | [First launch](launch.png) · [Returning](returning.png) · [Empty books](empty.png) · [Sample](sample.png) · [Narrow](narrow.png) |
| Import | [Drop targets](import.png) · [Mapping](mapping.png) · [Success and next action](imported.png) · [Duplicate](duplicate.png) · [One invalid file](invalid.png) · [Recorded conflict](conflict.png) |
| Matching | [Current overview](overview.png) · [Automatic](automatic.png) · [Review only](review-only.png) · [Alternatives](alternatives.png) |
| Review and allocation | [Suggestion](review.png) · [Manual](manual.png) · [Preview](preview.png) · [Split](split.png) · [Changed balance](stale.png) · [Partial](partial.png) · [Saved](saved.png) |
| Results | [Balances](balances.png) · [Reversal preview](reversal.png) · [History](history.png) · [Clear books](complete.png) · [Export](export.png) |

## Verification

| Final run | Passed | Failed | Skipped |
| --- | ---: | ---: | ---: |
| Python 3.12, pytest | 107 | 0 | 0 |
| Java 21, offline Maven verify with PostgreSQL and local processor | 49 | 0 | 0 |
| Angular tests | 12 | 0 | 0 |
| Playwright, production Angular through Nginx, Edge, one worker | 12 | 0 | 0 |
| .NET launcher checks | 6 | 0 | 0 |
| Total | 186 | 0 | 0 |

- Production build, Spotless, ESLint, Prettier and both Compose configuration checks passed. The initial browser run passed six of eight. Selecting a record hid search prematurely, and a history assertion looked for a decision in a collapsed allocation. Kept search open and checked the reason in both places. The final run included all eight original scenarios and four additions. Earlier Angular build errors in the history pipe import and recent workspace type were fixed before the passing build.
- Tests used local PostgreSQL 17.9 with SCRAM and separate checks, application and acceptance databases in an isolated cluster. Listeners used 127.0.0.1. After a Spring and PostgreSQL restart, SHA-256 comparisons matched for 13 workspace JSONL files and 16 original reports. Current-work fields matched excluding the read time and three newly added guidance fields. Both databases and the browser tests used synthetic records. No user database, remote provider or Docker volume was required.
- Real browser checks included label-based file selection, a drop event, keyboard activation, native disclosures, stale edits, unchanged replay, review-only matching, positive-balance pagination, long identifiers, mobile-width reflow, reduced motion and a CSS zoom stress check at 2×. The screen index is a visual record. These checks do not certify keyboard-only, assistive technology or native browser zoom usability.
- All five CSVs opened read-only in local Excel 16.0. Used ranges had no formulas. PowerShell parsed five payments, four invoices, six allocation lines, two summary rows and three work rows. The work example came from the conflict workspace. Formula-like operator and reason fields, embedded quotes, commas and line breaks remained text. Excel read CAD 130 from the summary. Java checked the exact CSV spelling of 90071992547409.93. Import long numbers as text to avoid spreadsheet rounding.
- The existing Docker launcher was packaged locally under ignored `.tools/p34/recheck`. The final test ZIP `clerklet-v4.1.1-windows-x64.zip` has SHA-256 `998cdc7f9d0550643220a4aca497a06e353d325c82899b717abe72d21fa83780`. Verified allowlisted files, archive checksum, extracted window title and both fallbacks with a missing configuration. The test ZIP exercises the launcher only. Its image version defaults are unsuitable for shipping the redesigned UI. No release or tag was created.

### Financial checks

| Fixture | Observed result |
| --- | --- |
| Maple | Preview left zero allocated. Manual posting applied CAD 80 and left zero on both sides. Whole-group reversal restored CAD 80 in the preview and reopened the balances. |
| Competing edits | A proposal for 80 became stale after a separate 5. A manual preview became stale after another 5. A fresh posting of 20 left 50, with no invented proposal decisions. |
| Subset and partial | Confirming 40 left the 60 pair discoverable. Reversing restored 100. Applying 14.25 from 25 left 10.75 on the payment and its invoice. |
| Oak | Two payments settled one CAD 60 invoice. Two more paid two invoices in three lines. CAD 130 and automatic USD 35 remained separate. Another browser case split a single CAD 25 payment across two invoices, leaving 10. |
| Overpayment and evidence | A reference applied 10 of 15. Applying the excess elsewhere left zero unapplied and 255 outstanding. Rejected evidence remained visible. |
| History | Original matching bytes remained stable across review and reversal. Integration checks cover revision mismatch, concurrent posting, invalid amounts, currency and customer controls, reversal replay and migration. |

### Developer notes

- Keep all existing routes and exports. Under `/api/v4/workspaces`, `GET /recent` pages by most recent recorded activity. Under `/{workspace}`, `GET /register` returns the page and applied minor-unit amounts keyed by record. Both registers accept currency and APPLIED filters before paging. The archived balance shape stays unchanged.
- `GET /current-work` adds `newRecordsSinceRun`, `latestAutoReferences` and `latestAutomaticAmounts`. These guide the next action, preserve the last matching choice and explain the latest run independently of current balances. The amounts are historical postings by currency. Reading never initiates a run.
- `GET /allocations/{settlement}/reverse/preview` computes the current and restored balances for every endpoint. The UI sends the returned revision as `expectedRevision` when reversing. Older callers can omit it. Replay identity includes it when present. The existing workspace lock, validations, whole-group semantics and immutable ledger remain in force.
- `GET /reports/{report}.csv` accepts invoices, payments, allocations, work and summary. One repeatable-read transaction per download. UTF-8 BOM, RFC 4180 quoting, explicit currencies, exact decimal amounts and signed reversal lines. Risky text receives a leading apostrophe. Work groups may repeat related balances. Rejected batches have no currency and belong in work, outside currency summaries. Original uploads are unmodified and may contain unsafe spreadsheet content.
- The operator name, case draft and verified mappings live in workspace memory. Restoration checks workspace, case, records, revision, latest match and import and decision counts. Closing the workspace clears this convenience state. The sample uses its existing separate workspace.
- Repeat with a disposable empty database and the local processor, following [local development](../v4-deployment.md#native-development). Point `WORKSPACE_BASE_URL` at the fresh build, set `PLAYWRIGHT_CHANNEL=msedge`, `E2E_ADVISORY_MODE=mock` for a mock processor and optionally `CLERKLET_SCREENSHOTS` to an empty output directory. Run `npm run e2e -- --workers=1` from frontend. Never capture a directory of real workspace names.

## Manual acceptance

**Owner.** Start from a fresh disposable database. Use the [customer guide](../clerklet.md) examples with unfamiliar headings. Check first launch, sample isolation and returning by workspace name. Import just invoices, repeat the file and then change an amount under the same number. Confirm no change from preview or duplicates and preserve the rejection explicitly. Compare current work, historical reports and all five exports.

Use a second workspace for the Maple pair. Explain the posting choice before selecting Match. Compare a blank reference with an explicit reference under both settings. Apply 20 manually, verify 60 on both sides, then finish the pair. Reverse the last group and check restored balances and actor evidence. Repeat with a split and two sessions. Verify an intervening write blocks the old confirmation. Check focus, contrast, long text, keyboard-only use, screen reader announcements, native 200% zoom and reduced motion on a small laptop.

**First-time users.** Recruit five independent small-business users. Give each a disposable workspace environment and two synthetic files. Ask them to apply the payment, explain what remains owed, download a useful report and show how they would undo the change. Do not coach or point out controls. Record task time, interaction counts, mistakes, prompts and understanding of automatic posting. Test whether straightforward reconciliation takes under five minutes. Any unintended posting needs investigation before release.

## Open gates

The Docker Desktop Linux engine pipe was unavailable outside the sandbox. Container startup and volume persistence need a Docker host. Before distributing, align and qualify new image and package versions, complete trademark, redistribution, licensing and signing checks, and validate backup and restore on disposable data. Standalone Windows deployment, clean-machine compatibility, analytics, live-provider checks and an independent usability study were outside this verification. No new rejected-evidence clearance path was added. Large queues still depend on the full current-work read model and have no new performance qualification.
