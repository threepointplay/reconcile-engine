import base64
import hashlib
import json
from io import BytesIO
from pathlib import Path
from typing import Any
from uuid import uuid4

import pytest
from _pytest.monkeypatch import MonkeyPatch
from typer.testing import CliRunner

from reconcile_engine import processor
from reconcile_engine.cli import app
from reconcile_engine.processor import application

EXAMPLES = Path(__file__).resolve().parents[1] / "examples"


def request() -> dict[str, Any]:
    document: dict[str, Any] = {
        "version": 1,
        "jobId": str(uuid4()),
        "runId": str(uuid4()),
        "reviewWindowDays": 7,
        "aiEnabled": False,
    }
    for kind in ("invoices", "payments"):
        data = (EXAMPLES / f"{kind}.csv").read_bytes()
        document[kind] = {
            "content": base64.b64encode(data).decode(),
            "sha256": hashlib.sha256(data).hexdigest(),
        }
    return document


def submit(document: dict[str, Any]) -> tuple[str, dict[str, Any]]:
    body = json.dumps(document).encode()
    status = ""

    def capture(response: str, headers: list[tuple[str, str]], exc_info: Any = None) -> Any:
        nonlocal status
        status = response

    output = application(
        {
            "REQUEST_METHOD": "POST",
            "PATH_INFO": "/internal/v1/reconciliations",
            "CONTENT_LENGTH": str(len(body)),
            "wsgi.input": BytesIO(body),
        },
        capture,
    )
    result: dict[str, Any] = json.loads(b"".join(output))
    return status, result


def test_deterministic_processor_repeats_and_matches_cli(
    tmp_path: Path, monkeypatch: MonkeyPatch
) -> None:
    document = request()
    monkeypatch.chdir(EXAMPLES)
    output = CliRunner().invoke(
        app,
        [
            "run",
            "--invoices",
            "invoices.csv",
            "--payments",
            "payments.csv",
            "--output",
            str(tmp_path),
        ],
    )
    assert output.exit_code == 0, output.output

    status, result = submit(document)

    assert status.startswith("200")
    assert result == submit(document)[1]
    assert result["runId"] == document["runId"]
    assert result["invoiceSha256"] == document["invoices"]["sha256"]
    assert result["advisory"] == []
    for artifact in result["artifacts"]:
        content = base64.b64decode(artifact["content"])
        assert content == (tmp_path / artifact["name"]).read_bytes()
        assert hashlib.sha256(content).hexdigest() == artifact["sha256"]


@pytest.mark.parametrize("issue", ["fingerprint", "header", "version"])
def test_invalid_inputs_return_structured_failures(issue: str) -> None:
    document = request()
    if issue == "fingerprint":
        document["invoices"]["sha256"] = "0" * 64
    elif issue == "header":
        content = b"not_an_invoice_header\n"
        document["invoices"] = {
            "content": base64.b64encode(content).decode(),
            "sha256": hashlib.sha256(content).hexdigest(),
        }
    else:
        document["version"] = 2

    status, result = submit(document)

    assert status.startswith("400" if issue == "version" else "422")
    assert result["code"] == ("INVALID_CONTRACT" if issue == "version" else "INVALID_INPUT")


def test_ai_unavailable_preserves_deterministic_controls(monkeypatch: MonkeyPatch) -> None:
    monkeypatch.delenv("RECONCILE_AI_ENDPOINT", raising=False)
    document = request()
    sources = {
        "invoices": b"invoice_id,customer_id,invoice_date,amount,currency,description\n"
        b"I-1,C-1,2026-01-01,15.00,CAD,Hardware order 42\n",
        "payments": b"payment_id,invoice_reference,payment_date,amount,currency,description\n"
        b"P-1,,2026-01-02,15.00,CAD,Hardware order 42\n",
    }
    for kind, content in sources.items():
        document[kind] = {
            "content": base64.b64encode(content).decode(),
            "sha256": hashlib.sha256(content).hexdigest(),
        }
    baseline = submit(document)[1]

    document["aiEnabled"] = True
    status, result = submit(document)

    assert status.startswith("200")
    assert result["controlTotals"] == baseline["controlTotals"]
    assert any(row["status"] == "unavailable" for row in result["advisory"])


def test_candidate_limit_fails_before_publication(monkeypatch: MonkeyPatch) -> None:
    monkeypatch.setattr(processor, "MAX_CANDIDATES", 1)

    status, error = submit(request())

    assert status.startswith("422")
    assert error["code"] == "INVALID_INPUT"
    assert "Candidate count" in error["message"]


def test_uses_engine_normalized_currency_and_keeps_original() -> None:
    document = request()
    data = (
        (EXAMPLES / "payments.csv")
        .read_text(encoding="utf-8")
        .replace(",CAD,", ",\u00a0CAD\u00a0,")
    )
    content = data.encode()
    document["payments"] = {
        "content": base64.b64encode(content).decode(),
        "sha256": hashlib.sha256(content).hexdigest(),
    }

    status, result = submit(document)

    assert status.startswith("200")
    assert any(
        row["record_kind"] == "payment"
        and row["raw_currency"] == "\u00a0CAD\u00a0"
        and row["currency"] == "CAD"
        for row in result["exceptions"]
    )
