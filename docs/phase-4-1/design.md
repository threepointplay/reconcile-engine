# Clerklet 4.1 interaction plan and inventory

Baseline 84ce1be5 on feature/phase-3-4-clerklet. Inspected the [previous design](../phase-3-4/design.md), [checkpoints](../phase-3-4/progress.md), [acceptance record](../phase-3-4/README.md), [current work contract](../phase-2/current-work.md), finance components, controllers, services, migrations and browser scenarios.

| Existing capability | Intended interaction |
| --- | --- |
| Start, recent pages, isolated sample, earlier V3 runs | Preserve first launch and navigation. Promote Continue with live status for the last real workspace. Make creation and sample secondary. |
| Drop or select one or both CSVs, mapping examples, verified reuse, validation, independent posting, duplicates, conflicts, explicit evidence | Keep all paths. Show the established source in advanced import options with a warning and explicit choice for ambiguous histories. |
| Overview, currency controls, automatic references, review only, window and limits | Preserve exact controls and explicit matching. Show the latest committed amounts with a small receipt, separate review status below balances and a route to reports. |
| Searchable split queue, historical cases, related records, alternatives, preview, confirm, reject, dismissal | Emphasize payment and remaining money. Keep group comparison, selection, paging and evidence. Distinguish closing a saved case from leaving an individual payment unapplied. |
| Optional V4 ranking and legacy advisory | Disclose ranking beside saved suggestions. Explain provider disclosure before explicit request. Keep off, mock, live configuration, eligibility checks and human approval. No calls on load. |
| Manual draft, prefill, available search, paging, multi-line groups, preview, stale recovery and posting | Start with the known payment and compatible open invoices. Offer broader search and advanced lines explicitly. Preserve the server customer lock, currency rules and atomic posting. |
| Both registers, history, original files, group reversal, technical details | Add payment reviews to balances and history. Remember an editable reviewer locally per workspace, never imply authentication. |
| Five spreadsheet reports, current JSON, workspace and original run JSONL | Retain downloads and exact residual amounts. Keep original run evidence stable. |

## Payment decisions

V4 dismissal ends one saved case. Its mandatory exception key, final state and proposal constraints cannot identify individual payments in live groups or work before a run. Add one immutable payment decision relation using the existing workspace lock, actor, reason, replay, history and current-work infrastructure. No synthetic exceptions or ledger entries. An explicit Leave or Reopen records a payment, remaining minor units, currency, time, reviewer and reason.

Rebuild current work from balances. Compare the latest decision with material evidence for this payment, including balance activity, same-customer and currency invoices and relevant alternatives. Do not key persistence to the run or global revision. Serialize writes, check a fresh token under lock, replay identical commands, reject stale decisions. Keep untouched group members visible, exclude lines using held payments and prevent automatic reapplication. Only assessed actionable payments qualify. Blocked evidence, invalid batches and search limits stay visible. Explicit reopening and changed evidence retain earlier events.

Only acknowledge review completion with valid assessed controls, payments present, no active issues and all positive payment balances covered. Retain separate outstanding and unapplied amounts per currency. Verify CAD 240/255 (94.1%), CAD 15 unapplied, CAD 40 owed, USD independently. Use isolated PostgreSQL, offline processor tests and real Edge with synthetic fixtures, restart, migration, replay, multi-payment, stale and visual checks. Keep the approved palette, system type, focus, reflow and reduced motion.
