import csv
import re
from pathlib import Path

import pytest
from typer.testing import CliRunner

from reconcile_engine.cli import app

EXAMPLES = Path(__file__).resolve().parents[1] / "examples"
EXPECTED_FILES = {
    "summary.csv",
    "control_totals.csv",
    "matches.csv",
    "invoice_status.csv",
    "exceptions.csv",
    "review_candidates.csv",
    "report.html",
}
runner = CliRunner()


def _args(
    output: Path,
    invoices: Path = EXAMPLES / "invoices.csv",
    payments: Path = EXAMPLES / "payments.csv",
) -> list[str]:
    return [
        "run",
        "--invoices",
        str(invoices),
        "--payments",
        str(payments),
        "--output",
        str(output),
    ]


def _records(path: Path) -> list[dict[str, str]]:
    with path.open(encoding="utf-8", newline="") as file:
        return list(csv.DictReader(file))


def test_cli_demo_reports_and_deterministic_replacement(tmp_path: Path) -> None:
    output = tmp_path / "reports"
    run = runner.invoke(app, _args(output))
    assert run.exit_code == 0, run.output
    assert "Integrity checks passed. 5 confirmed payment links, 33 exception records." in run.output
    assert {path.name for path in output.iterdir()} == EXPECTED_FILES
    summary = {row["metric"]: row["count"] for row in _records(output / "summary.csv")}
    assert summary == {
        "accepted_invoices": "11",
        "accepted_payments": "15",
        "ambiguous_records": "5",
        "confirmed_payments": "5",
        "duplicate_groups": "5",
        "duplicate_records": "10",
        "fully_settled_invoices": "3",
        "invalid_records": "5",
        "invoice_count": "18",
        "overpaid_invoice_groups": "1",
        "overpaid_payments": "2",
        "partially_settled_invoices": "1",
        "payment_count": "23",
        "unmatched_invoices": "6",
        "unmatched_payments": "8",
        "unresolved_payments": "10",
    }
    cad_payments = next(
        row
        for row in _records(output / "control_totals.csv")
        if row["record_kind"] == "payment" and row["currency"] == "CAD"
    )
    assert (cad_payments["confirmed_minor"], cad_payments["unresolved_minor"]) == (
        "122000",
        "46700",
    )
    html = (output / "report.html").read_text(encoding="utf-8")
    assert "Financial control totals" in html and "Exception categories" in html
    assert "1,220.00" in html and "467.00" in html
    assert all(f'href="{filename}"' in html for filename in EXPECTED_FILES - {"report.html"})
    baseline = {path.name: path.read_bytes() for path in output.iterdir()}
    unrelated = output / "notes.txt"
    unrelated.write_text("retained", encoding="utf-8")
    assert runner.invoke(app, _args(output)).exit_code == 0
    assert all((output / name).read_bytes() == value for name, value in baseline.items())
    assert unrelated.read_text(encoding="utf-8") == "retained"


def test_review_window_option_and_help(tmp_path: Path) -> None:
    output = tmp_path / "reports"
    run = runner.invoke(app, [*_args(output), "--review-window-days", "0"])
    assert run.exit_code == 0, run.output
    assert not _records(output / "review_candidates.csv")
    assert len(_records(output / "matches.csv")) == 5
    help_run = runner.invoke(app, ["run", "--help"])
    assert help_run.exit_code == 0
    normalized_help = re.sub(r"\s+|\x1b\[[0-?]*[ -/]*[@-~]", "", help_run.output)
    assert "--review-window-days" in normalized_help
    invalid_option = runner.invoke(app, [*_args(output), "--review-window-days", "-1"])
    assert invalid_option.exit_code == 2


def test_fatal_input_reports_error_without_creating_outputs(tmp_path: Path) -> None:
    output = tmp_path / "reports"
    invoices = tmp_path / "bad.csv"
    invoices.write_text("invoice_id,amount\n", encoding="utf-8")
    run = runner.invoke(app, _args(output, invoices))
    assert run.exit_code == 1
    assert "missing required columns" in run.stderr
    assert not output.exists()


def test_output_failure_preserves_preexisting_files(tmp_path: Path) -> None:
    output = tmp_path / "reports"
    (output / "report.html").mkdir(parents=True)
    summary = output / "summary.csv"
    summary.write_text("old summary", encoding="utf-8")
    run = runner.invoke(app, _args(output))
    assert run.exit_code == 1
    assert "Report destination is not a file" in run.stderr
    assert summary.read_text(encoding="utf-8") == "old summary"
    assert not (output / "matches.csv").exists()


def test_report_output_cannot_overwrite_an_input(tmp_path: Path) -> None:
    invoice = tmp_path / "summary.csv"
    original = (EXAMPLES / "invoices.csv").read_bytes()
    invoice.write_bytes(original)
    run = runner.invoke(app, _args(tmp_path, invoice))
    assert run.exit_code == 1
    assert "report destination overlaps an input file" in run.stderr
    assert invoice.read_bytes() == original


def test_publish_failure_restores_previous_reports(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    output = tmp_path / "reports"
    assert runner.invoke(app, _args(output)).exit_code == 0
    baseline = {path.name: path.read_bytes() for path in output.iterdir()}
    replace = Path.replace

    def fail_html(source: Path, target: Path) -> Path:
        if source.parent.name == ".reconcile-staging" and source.name == "report.html":
            raise OSError("report.html is locked")
        return replace(source, target)

    monkeypatch.setattr(Path, "replace", fail_html)
    run = runner.invoke(app, [*_args(output), "--review-window-days", "0"])
    assert run.exit_code == 1
    assert "report.html is locked" in run.stderr
    assert {path.name: path.read_bytes() for path in output.iterdir()} == baseline


def test_html_escapes_ids_and_source_paths_and_csv_preserves_them(tmp_path: Path) -> None:
    invoice = tmp_path / "invoices&demo.csv"
    payment = tmp_path / "payments.csv"
    invoice_id = "<script>alert(1)</script>"
    invoice.write_text(
        f"invoice_id,customer_id,invoice_date,amount,currency\n{invoice_id},C,2025-01-01,1,USD\n",
        encoding="utf-8",
    )
    payment.write_text(
        f"payment_id,invoice_reference,payment_date,amount,currency\nP,{invoice_id},2025-01-01,1,USD\n",
        encoding="utf-8",
    )
    output = tmp_path / "reports"
    run = runner.invoke(app, _args(output, invoice, payment))
    assert run.exit_code == 0, run.output
    html = (output / "report.html").read_text(encoding="utf-8")
    assert invoice_id not in html
    assert "&lt;script&gt;alert(1)&lt;/script&gt;" in html
    assert "invoices&amp;demo.csv" in html
    assert _records(output / "matches.csv")[0]["invoice_id"] == invoice_id
