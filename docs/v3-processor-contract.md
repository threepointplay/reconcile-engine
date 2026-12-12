# Python processing API v1

The Java worker calls `POST /internal/v1/reconciliations` with JSON. Python owns the CSV parser, DuckDB computation and checks, candidate generation, advisory validation, and report writing. The processor does not have a workspace database connection. `GET /health` reports processor readiness.

```json
{
  "version": 1,
  "runId": "e943923a-af42-45f6-89a4-146b2a7722c6",
  "jobId": "5b257898-dbd4-4ebb-b91f-9cea274ae102",
  "reviewWindowDays": 7,
  "aiEnabled": false,
  "invoices": { "sha256": "<64 hexadecimal characters>", "content": "<base64 CSV bytes>" },
  "payments": { "sha256": "<64 hexadecimal characters>", "content": "<base64 CSV bytes>" }
}
```

Both request IDs remain stable when an attempt is repeated. The processor verifies the SHA-256 of each decoded source. It uses logical source names `invoices.csv` and `payments.csv` so exports never contain scratch paths. Original display filenames and the unmodified bytes remain in PostgreSQL.

A successful response includes the version, run and job IDs, options, `invoiceSha256`, `paymentSha256`, and these collections.

| Field | Contents |
| --- | --- |
| `summary` | Original `metric` and `count` rows |
| `controlTotals` | Original currency and source-type control rows |
| `matches`, `invoiceStatus` | Original match and invoice-balance snapshot rows |
| `exceptions` | Original exception rows with physical CSV line numbers, raw-record JSON, engine-normalized currency, and normalized event date when present |
| `candidates` | Deterministic evidence keyed by payment and invoice source lines, with currency, amount, date distance, and candidate count |
| `advisory` | Advisory recommendation or abstention rows. Recommendation invoice lines reference the same candidate pool. Empty when AI is disabled. |
| `artifacts` | Each file has a fixed `name`, `sha256`, and base64 `content` |

Engine table column names retain their CSV spelling. Every non-null `*_minor` field is a decimal string. Dates use ISO calendar dates. Other numeric fields represent counts, ranks, physical source lines, or nonfinancial diagnostics. The six original CSVs and `report.html` are always returned after success. `ai_review.csv` is present when advisory processing was requested.

Java compares IDs, options, source fingerprints, per-currency accounting identities, evidence relationships, and the digest of every artifact before publishing. The database records a SHA-256 digest of the entire successful wire response. Original CSV bytes are independently downloadable. Source rows failing recoverable business rules still yield a successful job with exceptions.

For each reported candidate, Java reads the stored CSV bytes and binds both physical source lines and original identifiers to eligible source records. It checks the missing reference, supplied customer consistency, exact positive minor-unit amounts, and currency. It computes the absolute day distance from the original dates, compares the reported distance, and enforces the run's review window. An invoice must have its full original balance and zero eligible explicit links, including links in an overpaid group. A contradictory customer disqualifies that payment's explicit link. Java uses the checked candidate amounts and source lines when publishing. Python still generates and counts candidates and produces the original reports.

| HTTP outcome | Workspace handling |
| --- | --- |
| `200` | Validate the versioned result, then publish under the live job lease. Invalid results become terminal `INVALID_RESULT` failures. |
| `400`, `413` | Contract rejection or request size. The workspace records a terminal contract failure. |
| `422 INVALID_INPUT` | Structural input validation or workspace result limit. The workspace displays the validation failure. |
| `500 INTEGRITY_FAILURE` | A deterministic check failed. The job fails without publishing results. |
| Other `5xx`, `429`, or transport failure | The workspace retries while attempts remain. |

Requests contain the input bytes, so the processor can recompute without shared files. It writes reports to an isolated temporary directory and returns them with hashes. A retry may repeat advisory calls, whose responses can vary. The PostgreSQL lease token determines which attempt, if any, can publish.
