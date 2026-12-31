# Current work and financial progress

## Condition definitions and lifecycle

The source of truth at read time is the PostgreSQL balance view over active allocation lines. Read the workspace, controls, records, latest run, decisions and imports in one read-only repeatable-read transaction. Never call a posting command to refresh. A run remains a record of the search and any automatic postings it made. Its report continues to show original evidence. Review history records only explicit operator decisions.

| Condition | Unit and lifecycle |
|---|---|
| Unallocated cash | Each payment with positive remaining cents belongs to one current payment group. Unapplied means untouched, partial means some applied. Zero removes it from cash work. Count records by status independently of groups. |
| Excess | A residual after this payment contributed to settling all its identified, compatible named invoices is unapplied overpayment. A closed target paid by someone else is insufficient evidence. Other partials retain their actual balance without assuming intent. |
| Debt | Every positive invoice is discoverable in Invoices, including partials. Debt by itself creates no review case. |
| Candidates | Reuse the Java matcher with automatic posting disabled and the latest window (30 days before a run). Evaluate explicit claims together, then customer, currency and source partitions. Keep competing claims and ambiguous alternatives together as defined by the matcher. Count a partition once, never sum proposal lines into progress. |
| Missing or contradictory evidence | Check named references against the same source, including closed targets. Missing or ambiguous names, conflicting customer or currency and missing customer without a reference remain visible even after allocation. Recheck when new evidence arrives. A date-window or capacity problem alone applies only to open cash. Keep blocked records separate from freely confirmable proposals. |
| Rejected input | One warning per recorded invalid batch, identifying source conflicts separately from other validation errors. A rejected batch has no authoritative currency. Keep it outside currency totals. Duplicate-only successful imports add history without adding work. Preview adds neither. There is no existing source-correction disposition, so retain rejected evidence for inspection. |
| Limited search | Preserve all affected open records even if historical evidence was capped. Identify limited partitions and workspace-wide unassessed balances separately from a successful search with no candidates. Never infer completion from absence of proposals. |
| Decisions | Dismissal ends review of that saved case only. Rejection excludes that proposal from confirmation. Neither changes balances nor clears source issues. Rejections and reversals retain automatic posting protections. Confirmation posts only its lines. A manual action can cite the originating case but creates no proposal decision. |

On each read rebuild groups after imports, automatic posting, partial, independent or multi-line posting, confirmation and whole-group reversal. A prior empty run or final decision cannot suppress reopened work. Only expose direct review controls for an open, corresponding latest-run case with matching evidence and feasible lines. Fresh alternatives without a saved proposal can guide an editable manual allocation. Re-evaluate after conflicts and require a fresh preview. Preserve operator input where safe. Only prefill an unambiguous selection.

Report current assessment separately from recorded run coverage (no run, changed since run, limited or current). Include snapshot time, financial revision, run identity and counts of imports and reviews. These append-only histories can change without a revision increment. Never use revision alone as a cache key. Provide a separate versioned current snapshot download. Keep original run and workspace export meanings.

For each currency, payment total = allocated + unapplied and invoice total = allocated + outstanding. Values are exact minor-unit strings. Report status counts and distinct conditions by category, including blocked and unassessed subsets. Attribute a cross-currency contradiction to its payment and retain each target currency. Never combine money across currencies. Fully applied cash says nothing about outstanding debt, unresolved evidence or coverage.

## Regression matrix

| Fixture | Required observation |
|---|---|
| Empty, one-sided, no run | Import guidance, accessible debt, unknown run coverage, no posting on reads |
| F1, F4, manual full and partial | 80 becomes zero or 100 becomes 60, no invented review, contradictory and rejected evidence survives |
| F2, reversal after zero cases, confirmation or automatic posting | Restored endpoints appear immediately, immutable report and decisions, no silent automatic repost |
| F3, 40 and 60 group, independent and multi-line edits | Confirming 40 leaves 60, recompute all affected groups and both controls |
| Excess, new counterpart, competing references, limited search | 15 less 10 leaves 5, refresh eligibility without writing, expose all unassessed balances |
| Reject, dismiss, duplicate and rejected imports | Correct scoped disposition, fresh non-financial history, no hidden cash or revision drift |
| F5, F6, closed records and 26+ matches | Positive filter before pagination, stable selected lines, closed history without allocation |
| F7, two editors and interrupted responses | Old preview cannot post, reload balances, retain safe draft and evidence, identical request replay posts once |
| Multiple currencies, restart and exports | Independent exact equations, no lost history or projection rebuild, stable historical bytes, current download agrees with current work |

## V4 API contract

All paths below are relative to `/api/v4/workspaces/{workspace}`. The existing OpenAPI endpoint and request formats remain available.

| Request | Result |
|---|---|
| `GET /current-work` | One uncached version 1 JSON snapshot. `?download=true` returns the same representation as an attachment evaluated at download time. |
| `GET /records?kind=invoice&status=AVAILABLE&search=green&page=0&size=25` | Existing page contract. `AVAILABLE` filters positive remaining amounts in SQL before the count, ordering and offset. Works for either kind and includes partials. |
| `POST /allocations/balances` | Read-only lookup of up to 400 selected record UUIDs in a JSON array. Returns workspace balances including zeroes. Join by ID, independent of order and search page. |
| `POST /allocations` | Optional `sourceExceptionId` must reference this workspace and share a record with the submitted lines. The immutable settlement response includes that field. It participates in replay identity when present. Requests without it keep their earlier fingerprint. |
| `POST /runs` | A fresh request with no imported records fails with `EMPTY_WORKSPACE`. An exact retry retains the original result. |
| `GET /runs/{run}/exceptions` and `GET /runs/{run}/report` | The first shows saved evidence with recorded review states. The second retains the original report, including its initial open cases and automatic lines. |

### Reading a snapshot

- `workspaceId`, `asOf` (PostgreSQL transaction start), `version`, `revision`, `imports`, `reviews`, `latestRunId`, `endingRevision` and `windowDays` identify the basis. Counts include all recorded batches and decisions, respectively. Run ID and ending revision are null before the first run. Treat every response as a fresh read. Concurrent commits can change a later download.
- `runCoverage` is `NO_RUN`, `STALE`, `LIMITED` or `CURRENT`. Changed revision takes precedence over historical limits. `assessment` describes the live search independently as `EMPTY` (no accepted records), `LIMITED` or `ASSESSED` within matcher bounds. An empty ledger can have rejected batches. A current run can have outstanding balances.
- Each `progress[]` entry contains the existing exact `control` object, payment and invoice status count maps (`payments`, `invoices`, absent status means zero), and `counts` for that currency. Global and currency `counts` have `total = actionable + blocked + unassessed` and a `categories` frequency map. The three buckets are disjoint. Rejected batches appear only globally. The amount of unapplied cash comes from the control even when the payment's condition is blocked.
- `conditions[]` contains one entry per group, reference issue or rejected batch. `status` is `ACTIONABLE`, `BLOCKED` or `UNASSESSED`. `related` holds the live balance records. Their own currencies and statuses are authoritative. `id` is a navigation key derived from the first related record or rejected batch. Group membership can change. Never use it as a review or settlement ID.
- `sourceExceptionId` and `runId` associate a group with unambiguous latest-run evidence when available. Only `reviewState=OPEN` with an undecided proposal carrying a saved ID supports a proposal action. Matching requires the same category, related records and ordered allocation alternatives. Fresh suggestions have null proposal IDs. `CURRENT` means no direct saved-case review here. Final dispositions remain in run history. Use a separate manual preview for fresh suggestions.
- Stale preview, insufficient capacity or an intervening decision invalidates the displayed preview. Refresh the snapshot or selected records and submit a new preview before confirmation. For an uncertain transport outcome, an unchanged retry retains the request ID. A changed command must use a new ID.

### Implementation boundaries

[CurrentWork](../../backend/src/main/java/io/reconcile/workspace/finance/CurrentWork.java) reads the existing views, active lines and append-only evidence in one transaction. [WorkspaceMatcher](../../backend/src/main/java/io/reconcile/workspace/finance/WorkspaceMatcher.java) shares candidate generation between read and run paths. No refresh calls the run service's posting command, stores a projection, sends data to advisory services or appends a decision. The manual origin is stored with the settlement in the existing financial transaction. The Angular queue pages the returned condition list and fetches a fresh snapshot on refresh and after decisions. [Verification and acceptance](README.md) cover the resulting workflows.
