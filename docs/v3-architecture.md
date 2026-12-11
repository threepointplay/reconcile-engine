# V3 architecture and implementation plan

V3 runs as a local, single-workspace financial operations application. The Angular workspace imports two CSVs, follows reconciliation progress, and provides persistent exception investigation and audit history. The standalone CLI remains a supported entry point to the same engine.

```mermaid
flowchart LR
    Browser[Angular workspace] --> API[Spring Boot API and worker]
    API --> Database[(PostgreSQL)]
    API -->|Private HTTP v1| Processor[Python processor]
    Processor --> Engine[Existing DuckDB pipeline]
    Processor -. Optional review .-> AI[Chat Completions provider]
```

## Baseline and boundaries

The pre-V3 baseline at `88e013e` passed all 85 pytest tests on Python 3.12. The existing engine owns CSV parsing, normalization, duplicate and overpayment handling, candidate eligibility, and the six authoritative export tables. Its SQL verifies record coverage and per-currency identities before the optional AI review runs. The provider and its response validator remain Python components. Benchmarks continue to measure the standalone engine and advisory methods.

Java 21 and Spring Boot own submission, job leases, validated publication, investigation, and review. PostgreSQL stores the original input bytes and metadata, immutable engine results, downloadable artifacts, and subsequent review and allocation records. Flyway owns schema changes. Use Spring Data JPA for run reads and explicit SQL for claim fencing, conflict handling, and financial transactions. The Python processor has no application database credentials. It accepts bytes through a private versioned HTTP contract and returns results, provenance digests, and generated artifacts. Java publishes all results in one transaction after validation.

## Financial authority

The original engine result and artifacts are durable evidence. Human review changes workflow state. A separately requested exact allocation may link an accepted missing-reference payment to an originally unmatched invoice from its deterministic candidate set. It requires both sides to remain available, the same currency, and full equal amounts. This is an explicit V3 authorization supported by the existing full-settlement accounting model. The authoritative application view combines original confirmations with committed resolutions and applies the same delta to confirmed and unresolved totals in each currency.

General allocations, adjustments, reference corrections outside the candidate set, and reversal policy remain open accounting questions. The application can record evidence and review decisions for these cases. Optional AI recommendations remain advisory and carry no allocation authority.

## Implementation sequence

1. Build the typed processor contract with deterministic CLI parity tests.
2. Add the Java application and Flyway schema, then connect ingestion, PostgreSQL claims, validated publication, and exception reads.
3. Add idempotent human review commands, version checks, exact settlement, and the transactional audit trail.
4. Build the Angular overview, import, run history, investigation, and audit views against the API.
5. Verify the workflow with PostgreSQL and Playwright, then document Compose, diagnostics, and the boundaries of verified behaviour.

Each attempt has a unique lease token. Java retries recoverable failures and abandoned attempts up to a finite limit. A stale attempt cannot publish after its lease expires. Reconciliation and optional provider calls can repeat after interruptions. The database commits one visible result per run.
