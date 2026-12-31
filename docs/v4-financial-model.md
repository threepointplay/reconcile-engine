# V4 financial model

## Source identity and monetary units

Each workspace has its own invoice obligations, payment receipts and allocation history. An invoice import supplies the **original invoice total**. A payment import supplies the **original payment amount**. The workspace derives outstanding and unapplied balances from active allocations. CAD and USD amounts use integer cents. PostgreSQL uses `bigint` for individual records and exact `numeric` for sums that may exceed the individual range. The API uses decimal strings for money, and the Angular editor parses decimal input with `BigInt`.

A record identity is the workspace, record type, source namespace and case-folded source identifier. Use the same namespace across exports that share invoice references. Rows with the same identity and normalized financial facts are duplicates. Changes in customer, reference, date, currency or amount are conflicts. A conflicting or invalid entry rejects the batch's financial changes atomically. A structurally readable submitted batch records its original bytes, filename, content hash, mapping, creation time and bounded validation report even when rejected. The same idempotency key replays the batch. A new key records a separate submission and detects existing records again. Files without stable source IDs require correction at the source before posting.

Default invoice headings are `invoice_id`, `customer_id`, `invoice_date`, `amount` and `currency`. Payment headings are `payment_id`, `payment_date`, `amount`, `currency` and optional `customer_id` and `invoice_reference`. Mapping a file preserves its original bytes and records the selected headings. Dates use `YYYY-MM-DD`. A CSV can contain up to 10,000 data records and 2 MiB. The import report uses logical CSV record numbers, including the header as record 1.

## Allocations and controls

Each allocation is a positive amount connecting one payment and one invoice. A settlement group may contain several edges. One invoice can receive several payments, and one payment can settle multiple invoices for the same customer. Groups can settle either side partially. An overpayment remains unapplied after the invoice is fully settled. Each payment and invoice can appear in more than one group if its balance permits. A payment with a missing customer can be allocated with source evidence, and its active allocations must agree on the invoice customer. A supplied customer ID that contradicts the invoice blocks allocation.

For each currency, the control view verifies both equations and checks every endpoint remains within its original amount.

```text
original invoice totals = active allocations + outstanding invoice balances
original payment totals = active allocations + unapplied payment balances
```

The controls independently sum active edges and balances. A failed check rolls back a financial write. The invoice statuses are Outstanding, Partial and Settled. Payment statuses are Unapplied, Partial and Allocated. Exception review has its own statuses Open, Confirmed, Rejected and Dismissed.

## Transactions, idempotency and history

Financial writes take a PostgreSQL `FOR UPDATE` lock on the workspace. The lock orders imports, matching, confirmations and reversals within a workspace. Writes for different workspaces can proceed concurrently. Manual and proposal confirmations carry a preview revision. A changed financial revision returns a conflict and requires a fresh preview. The application rechecks endpoint types, available balances, currency, customer identity and repeated payment–invoice pairs under the lock. Database foreign keys bind each edge to the right workspace, endpoint kind and currency. A database trigger independently enforces positive balance capacity and customer consistency. The settlement, its edges, any review decision and the updated controls commit in one transaction.

Settlement and review commands record an idempotency ID and fingerprint. An identical retry returns the original operation, and reusing a key for different input returns a conflict. Reverse an entire settlement group with a reason. The reversal references the original group, retains its edges and restores all affected balances. A uniqueness constraint permits one reversal per original group. Financial and review evidence tables enforce append-only history. A case can update its workflow status while its original evidence remains fixed.

## Migration and exports

Flyway applies four additive migrations on top of the V3 schema at migration 2. Migration 3 creates workspaces, imports, records, settlements, allocations and independent controls. Migration 4 adds matching runs, proposals and review decisions. Migration 5 protects financial and review history from edits and deletes. [Migration 6](../backend/src/main/resources/db/migration/V6__manual_case_origin.sql) adds an optional same-workspace source case to manual settlements. Existing entries retain a null origin. The existing immutability trigger protects the new column. The source case identifies the run and never implies approval of a proposal. The legacy API and Angular V3 views still open existing runs, inputs and reports. Persistent workspace balances start from explicitly imported original totals. The upgrade test migrates a V3 fixture and checks that source bytes survive and the V4 workspace starts empty.

[Current work](phase-2/current-work.md) is an on-demand read of committed financial conditions. Its versioned JSON download identifies the time, evidence coverage and per-currency progress. Blocked source issues can remain even when balances reach zero. The run-scoped review statuses describe decisions on the recorded evidence.

The workspace JSON Lines export includes current currency controls, both sets of balances, import metadata, allocations and reversals, run summaries, latest-run exceptions and review decisions. Original CSV files remain downloadable separately. A historical run report has the controls, source-backed cases and proposals recorded at run time plus its original automatic postings. It stays stable through later reviews or reversals.

[Persistent schema](../backend/src/main/resources/db/migration/V3__persistent_reconciliation.sql) · [Matching schema](../backend/src/main/resources/db/migration/V4__matching_and_review.sql) · [History constraints](../backend/src/main/resources/db/migration/V5__immutable_financial_history.sql) · [Allocation service](../backend/src/main/java/io/reconcile/workspace/finance/AllocationService.java) · [PostgreSQL integration tests](../backend/src/test/java/io/reconcile/workspace/WorkspaceIntegrationTest.java)
