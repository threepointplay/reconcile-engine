"""Private v1 processing boundary. The application owns all durable state."""

import base64
import binascii
import hashlib
import json
import logging
from dataclasses import replace
from pathlib import Path
from tempfile import TemporaryDirectory
from typing import Any, cast
from uuid import UUID
from wsgiref.types import StartResponse, WSGIEnvironment

import duckdb
from jinja2 import TemplateError

from .ai_provider import ChatCompletionsProvider
from .ai_review import analyze, review_cases, review_table
from .domain import InputError, IntegrityError, RecordKind, Settings, SourceRow, Table
from .engine import reconcile
from .group_advice import advice_mode, advise
from .ingestion import read_csv_bytes
from .reporting import AI_CSV, REPORT_FILENAMES, write_reports

MAX_FILE_BYTES = 2 * 1024 * 1024
MAX_REQUEST_BYTES = 6 * 1024 * 1024
MAX_RESULT_BYTES = 64 * 1024 * 1024
MAX_SOURCE_RECORDS = 10_000
MAX_CANDIDATES = 30_000
LOGGER = logging.getLogger(__name__)


def _digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _dataset(document: dict[str, Any], kind: RecordKind) -> tuple[tuple[SourceRow, ...], str]:
    try:
        data = base64.b64decode(document["content"], validate=True)
    except (binascii.Error, ValueError) as exc:
        raise InputError(f"Invalid {kind} encoding.") from exc

    digest = _digest(data)
    if not data or len(data) > MAX_FILE_BYTES or digest != document["sha256"]:
        raise InputError(f"Invalid {kind} size or fingerprint.")
    rows = read_csv_bytes(data, f"{kind}s.csv", kind, MAX_SOURCE_RECORDS)
    return rows, digest


def _records(table: Table) -> list[dict[str, object]]:
    # Browser and application readers must retain the full HUGEINT range from DuckDB.
    return [
        {
            name: str(value) if value is not None and name.endswith("_minor") else value
            for name, value in row.items()
        }
        for row in table.records()
    ]


def _exceptions(
    table: Table, invoices: tuple[SourceRow, ...], payments: tuple[SourceRow, ...]
) -> list[dict[str, object]]:
    # Export the engine's normalized currency alongside the original CSV value.
    source_rows = {(row.record_kind, row.source_row): row for row in (*invoices, *payments)}
    exceptions = _records(table)
    for record in exceptions:
        key = (cast(RecordKind, record["record_kind"]), cast(int, record["source_row"]))
        source = source_rows[key]
        record["currency"] = source.currency
        record["event_date"] = source.event_date
    return exceptions


def process(document: dict[str, Any]) -> dict[str, object]:
    """Return a fresh, self-contained result with no persistent service-side effects."""
    run_id = str(UUID(document["runId"]))
    job_id = str(UUID(document["jobId"]))
    if type(document["version"]) is not int or document["version"] != 1:
        raise ValueError("Unsupported processing contract.")
    days = document["reviewWindowDays"]
    ai_enabled = document["aiEnabled"]
    if type(days) is not int or type(ai_enabled) is not bool:
        raise ValueError("Invalid processing options.")

    settings = Settings(days)
    invoices, invoice_digest = _dataset(document["invoices"], "invoice")
    payments, payment_digest = _dataset(document["payments"], "payment")
    result = reconcile(invoices, payments, settings, candidate_limit=MAX_CANDIDATES)

    advisory = None
    if ai_enabled:
        try:
            provider = ChatCompletionsProvider.from_env()
            # Keep optional inference bounded within the application's attempt deadline.
            endpoint = replace(provider.endpoint, timeout=min(provider.endpoint.timeout, 20))
            provider = replace(provider, endpoint=endpoint)
        except ValueError:
            provider = None
        advisory = review_table(analyze(review_cases(result, invoices, payments), provider, 5))

    with TemporaryDirectory(prefix="reconcile-v3-") as directory:
        output = Path(directory)
        write_reports(result, output, ai_review=advisory)
        names = REPORT_FILENAMES if advisory is None else (*REPORT_FILENAMES, AI_CSV)
        artifacts = []
        artifact_size = 0
        for name in names:
            path = output / name
            artifact_size += path.stat().st_size
            if artifact_size > MAX_RESULT_BYTES // 2:
                raise InputError("Report size exceeds the workspace limit.")
            contents = path.read_bytes()
            artifacts.append(
                {
                    "name": name,
                    "sha256": _digest(contents),
                    "content": base64.b64encode(contents).decode("ascii"),
                }
            )

    return {
        "version": 1,
        "runId": run_id,
        "jobId": job_id,
        "invoiceSha256": invoice_digest,
        "paymentSha256": payment_digest,
        "reviewWindowDays": days,
        "aiEnabled": ai_enabled,
        "summary": _records(result.summary),
        "controlTotals": _records(result.control_totals),
        "matches": _records(result.matches),
        "invoiceStatus": _records(result.invoice_status),
        "exceptions": _exceptions(result.exceptions, invoices, payments),
        "candidates": _records(result.review_candidates),
        "advisory": _records(advisory) if advisory is not None else [],
        "artifacts": artifacts,
    }


def application(environ: WSGIEnvironment, start: StartResponse) -> list[bytes]:
    """Serve readiness and one bounded processing request. Results are safe to retry."""
    path = environ["PATH_INFO"]
    method = environ["REQUEST_METHOD"]
    if path == "/health" and method == "GET":
        return _respond(start, "200 OK", {"status": "UP"})
    if path == "/internal/v4/advice-mode" and method == "GET":
        return _respond(start, "200 OK", {"mode": advice_mode()})
    advisory = path == "/internal/v4/advice"
    if path not in {"/internal/v1/reconciliations", "/internal/v4/advice"} or method != "POST":
        return _respond(start, "404 Not Found", {"code": "NOT_FOUND"})

    try:
        length = int(environ.get("CONTENT_LENGTH") or 0)
        if not 0 < length <= (16_384 if advisory else MAX_REQUEST_BYTES):
            return _respond(start, "413 Content Too Large", {"code": "REQUEST_SIZE"})

        body = environ["wsgi.input"].read(length)
        document = json.loads(body)
        result = (
            advise(document, environ.get("HTTP_X_CLERKLET_ADVICE_MODE"))
            if advisory
            else process(document)
        )
        payload = json.dumps(result, default=str, ensure_ascii=True).encode("ascii")
        if len(payload) > MAX_RESULT_BYTES:
            raise InputError("Result size exceeds the workspace limit.")
    except InputError as exc:
        return _respond(
            start, "422 Unprocessable Content", {"code": "INVALID_INPUT", "message": str(exc)}
        )
    except (KeyError, TypeError, ValueError, AttributeError, RecursionError):
        return _respond(start, "400 Bad Request", {"code": "INVALID_CONTRACT"})
    except (IntegrityError, duckdb.Error, OSError, TemplateError) as exc:
        # Parser and SQL errors can include source values. Java logs the run and job IDs.
        LOGGER.error("processing_failure type=%s", type(exc).__name__)
        code = "INTEGRITY_FAILURE" if isinstance(exc, IntegrityError) else "PROCESSOR_FAILURE"
        return _respond(start, "500 Internal Server Error", {"code": code})

    start("200 OK", [("Content-Type", "application/json"), ("Content-Length", str(len(payload)))])
    return [payload]


def _respond(start: StartResponse, status: str, body: dict[str, str]) -> list[bytes]:
    payload = json.dumps(body).encode()
    start(status, [("Content-Type", "application/json"), ("Content-Length", str(len(payload)))])
    return [payload]
