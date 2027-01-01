# V3 architecture and financial integrity

V3 runs as a local, single-workspace financial operations application. The Angular workspace imports two CSVs, follows reconciliation progress, and provides persistent exception investigation and audit history. The standalone CLI remains a supported entry point to the same engine.

The [system diagram](../README.md#system-architecture) shows the browser and REST paths, PostgreSQL transaction boundary, and private processing API. The Python processor can call a local or hosted Chat Completions-compatible endpoint for optional candidate ranking. [LLM implementation and safeguards](llm-evaluation.md)

## Baseline and boundaries

The pre-V3 baseline at `88e013e` passed all 85 pytest tests on Python 3.12. The existing engine owns CSV parsing, normalization, duplicate and overpayment handling, candidate eligibility, and the six authoritative export tables. Its SQL verifies record coverage and per-currency identities before the optional AI review runs. The provider and its response validator remain Python components. Benchmarks continue to measure the standalone engine and advisory methods.

Java 21 and Spring Boot own submission, job leases, validated publication, investigation, and review. PostgreSQL stores the original input bytes and metadata, immutable engine results, downloadable artifacts, and subsequent review and allocation records. Flyway owns schema changes. Spring JDBC reads the run_overview view alongside the other queries and executes explicit SQL for claim fencing, conflict handling and financial transactions. The Python processor has no application database credentials. It accepts bytes through a private versioned HTTP contract and returns results, provenance digests, and generated artifacts. Java verifies candidate evidence against the stored source bytes and publishes all results in one transaction after validation.

## Financial authority

The original engine result and artifacts are durable evidence. Human review changes workflow state. A separately requested exact allocation may link an accepted missing-reference payment to an originally unmatched invoice from its deterministic candidate set. It requires both sides to remain available, the same currency, and full equal amounts. This is an explicit V3 authorization supported by the existing full-settlement accounting model. The authoritative application view combines original confirmations with committed resolutions and applies the same delta to confirmed and unresolved totals in each currency.

An explicit reference with contradictory normalized customer IDs produces a `customer_mismatch` payment exception. The engine excludes that payment from the referenced invoice's linked group. Other qualifying payments still form the group and determine its settlement outcome. Blank or absent payment customer IDs retain the existing eligibility behavior.

General allocations, adjustments, reference corrections outside the candidate set, and reversal policy remain open accounting questions. The application can record evidence and review decisions for these cases. Optional AI recommendations remain advisory and carry no allocation authority.

## PostgreSQL ownership

| Records | Ownership |
| --- | --- |
| `reconciliation_run`, `run_input` | The run preserves its options, original input bytes, display filenames, and SHA-256 fingerprints. Original files are retrieved by run and source type. |
| `processing_job` | The durable queue records attempts, leases, completion, and structured errors. A run has one job. |
| `result_snapshot`, `run_artifact` | The original summary, per-currency controls, confirmed matches, invoice balances, and rendered artifacts are written once. |
| `exception_record`, `candidate_evidence`, `ai_advisory` | Run-scoped original transaction evidence, indexed review queues, deterministic candidates, and advisory evidence. Only the exception's workflow state and version are updated. |
| `review_decision`, `financial_resolution`, `audit_event` | Append-only application operations with run-scoped foreign keys. The API derives current settlement totals from the original controls and committed resolutions. |

Application transactions enforce this write model. Operators with direct database access control the underlying trust boundary. Raw inputs and artifacts use PostgreSQL byte storage to keep publication and backup atomic in the local workspace.

## Durable processing

```mermaid
stateDiagram-v2
    [*] --> Queued: Submit run
    Queued --> Running: Claim available job
    Running --> Queued: Transient failure or expired lease with attempts left
    Running --> Failed: Terminal failure or retry limit
    Running --> Completed: Validate and publish
    Completed --> [*]
    Failed --> [*]
```

- A multipart submission carries an `Idempotency-Key` UUID. The same key and content replay the original run. A changed file, filename, or option under the same key returns HTTP 409. Input rows, job, and admission audit event commit together.
- Workers claim with `FOR UPDATE SKIP LOCKED`, an attempt counter, and a unique lease token valid for 180 seconds. Database time controls leasing. Capacity defaults to two in-flight jobs per backend instance. A queued retry has a short attempt-based delay. An expired lease is reclaimed by a poller. The third attempt is the final attempt.
- Worker completion holds the live job lock and transactionally publishes the result, all indexed evidence, report bytes, and the audit event. A stale token cannot finalize the run. If Java loses a successful processor response before commit, a later attempt may re-run DuckDB and call the AI provider again. There is one committed result per run and execution can repeat. A structural CSV error or failed integrity check is terminal.
- The internal transport, result validation, failure codes, and amount encoding are specified in the [processor contract](v3-processor-contract.md).

## Review state and allocation

| Action | Transition |
| --- | --- |
| Confirm association or reject candidate | An open, deferred, or evidence-requested exception becomes reviewed. Financial balances stay the same. |
| Defer or request evidence | An active exception moves to deferred or needs evidence. |
| Reopen | A reviewed, deferred, or evidence-requested exception returns to open when it has no allocation. |
| Add note | Keeps the current state and appends a new decision version. |
| Apply exact settlement | Explicitly authorizes the full payment against a still-available eligible invoice and closes the review. |

Every command carries a UUID and the exception version the operator saw. The expected version and any supplied candidate source line use integer JSON tokens. The transaction locks the exception, checks command replay before checking the expected version, validates the transition, and commits the decision and audit event together. A stale version or competing invoice claim returns HTTP 409. The next version records each decision, including notes. Audit events carry the before and after state and the reason.

An exact settlement requires a validated deterministic candidate for an accepted, unresolved missing-reference payment and an originally unmatched invoice. Amount and currency match exactly. The allocation transaction locks the invoice exception as well. Unique keys on the original payment exception and invoice source line prevent reuse within the run. A composite foreign key ties the allocation to the candidate's original amount and currency and another ties it to the explicit financial decision. A losing transaction rolls back its review decision and audit event.

For each payment currency, current confirmed amounts increase by the resolution total and current unresolved amounts decrease by the same total. The accepted amount is unchanged. Source amounts fit in signed 64-bit minor units. Aggregate arithmetic uses DuckDB `HUGEINT`, PostgreSQL exact numerics, Java `BigInteger`, and TypeScript `BigInt`. AI advisory records have no path to allocation without an explicit operator command.

The exception queue and detail show the original engine outcome alongside review allocation and workflow state. The queue can filter on each dimension. A payment-side decision can allocate an invoice while the invoice's own review workflow remains open. The current allocation is visible from either record.

## Scope

- A run is a self-contained reconciliation of two source exports. Allocation uniqueness is scoped to that run. There is no cross-run ledger or external posting.
- Exact settlements are final within the workspace. Reversal, overpayment allocation, credits, refunds, FX, general splits during review, and unmatched reference corrections need accounting policy beyond this release. The existing deterministic explicit-reference engine continues to handle its supported partial and split payments.
- The workspace binds to loopback by default. It uses operator-entered actor IDs and has no authentication, authorization, or multi-tenancy.
- The workspace accepts up to 2 MiB and 10,000 source records per file, with up to 30,000 candidate pairs and a 64 MiB processor response bound. The original CLI remains available for larger standalone batches. Browser downloads are the original engine reports and uploaded CSV bytes. The current application balances are available in the workspace summary and API.
