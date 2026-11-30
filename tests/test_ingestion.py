from datetime import date
from pathlib import Path

import pytest

from reconcile_engine.domain import InputError
from reconcile_engine.ingestion import read_csv

HEADER = "invoice_id,customer_id,invoice_date,amount,currency"


def test_invoice_file_with_bom_and_extra_column(tmp_path: Path) -> None:
    path = tmp_path / "invoices.csv"
    path.write_text(
        f"{HEADER},description\n"
        ' INV-001 , C-01 , 2025-01-02 ,10.20, cad ,"first line\nsecond line"\n'
        "\n"
        "INV-002,C-02,2025-01-03,0.01,USD,second invoice\n",
        encoding="utf-8-sig",
        newline="\n",
    )
    first, second = read_csv(path, "invoice")
    assert (first.record_id, first.identifier, first.customer_key) == (
        " INV-001 ",
        "inv-001",
        "c-01",
    )
    assert (first.event_date, first.amount_minor, first.currency) == (date(2025, 1, 2), 1020, "CAD")
    assert first.validation_error is None
    assert (first.source_file, first.source_row, second.source_row) == (str(path), 2, 5)
    assert "first line\\nsecond line" in first.raw_record


def test_nullable_reference_and_optional_columns(tmp_path: Path) -> None:
    path = tmp_path / "payments.csv"
    path.write_text(
        "currency,amount,payment_date,invoice_reference,payment_id\nUSD,0.01,2024-02-29,   ,A001\n",
        encoding="utf-8",
    )
    (row,) = read_csv(path, "payment")
    assert row.validation_error is None
    assert (row.invoice_reference, row.reference_key, row.customer_id) == ("   ", None, None)


@pytest.mark.parametrize(
    ("content", "message"),
    [
        ("", "empty CSV"),
        ("\n", "missing header"),
        ("invoice_id,amount\n", "missing required columns: currency, customer_id, invoice_date"),
        (f"{HEADER},amount\n", "headers must be nonblank and unique"),
        (f"{HEADER},\n", "headers must be nonblank and unique"),
        (f'{HEADER}\n"never closed\n', "2: malformed CSV"),
    ],
)
def test_fatal_schema_or_file_errors(tmp_path: Path, content: str, message: str) -> None:
    path = tmp_path / "broken.csv"
    path.write_text(content, encoding="utf-8")
    with pytest.raises(InputError, match=message):
        read_csv(path, "invoice")


def test_invalid_utf8(tmp_path: Path) -> None:
    path = tmp_path / "broken.csv"
    path.write_bytes(b"\xff")
    with pytest.raises(InputError, match="cannot read CSV"):
        read_csv(path, "invoice")


def test_payment_reference_header_is_required(tmp_path: Path) -> None:
    path = tmp_path / "payments.csv"
    path.write_text("payment_id,payment_date,amount,currency\n", encoding="utf-8")
    with pytest.raises(InputError, match="missing required columns: invoice_reference"):
        read_csv(path, "payment")


@pytest.mark.parametrize(
    ("record", "message", "minor"),
    [
        ("I-1,C-1,2025-02-29,10.00,CAD", "valid calendar date", 1000),
        ("I-1,C-1,20250101,10.00,CAD", "YYYY-MM-DD", 1000),
        ("I-1,C-1,2025-01-01,N/A,CAD", "plain decimal", None),
        ("I-1,C-1,2025-01-01,10.001,CAD", "two decimal places", None),
        ("I-1,C-1,2025-01-01,-10.00,CAD", "amount must be positive", -1000),
        ("I-1,C-1,2025-01-01,0.00,CAD", "amount must be positive", 0),
        ("I-1,C-1,2025-01-01,10.00,EUR", "currency must be CAD or USD", None),
        (" ,C-1,2025-01-01,10.00,CAD", "invoice_id is required", 1000),
        ("I-1,,2025-01-01,10.00,CAD", "customer_id is required", 1000),
        ("I-1,C-1,2025-01-01,10.00", "different field count", None),
        ("I-1,C-1,2025-01-01,10.00,USD,extra", "different field count", 1000),
    ],
)
def test_invalid_records_keep_source_and_quantifiable_amount(
    tmp_path: Path, record: str, message: str, minor: int | None
) -> None:
    path = tmp_path / "invoices.csv"
    path.write_text(f"{HEADER}\n{record}\nI-2,C-1,2025-01-01,3.00,CAD\n", encoding="utf-8")
    invalid, valid = read_csv(path, "invoice")
    assert invalid.validation_error and message in invalid.validation_error
    assert (invalid.source_file, invalid.source_row, invalid.amount_minor) == (str(path), 2, minor)
    assert valid.source_row == 3 and valid.validation_error is None
    if record.endswith(",extra"):
        assert '"extra_fields": ["extra"]' in invalid.raw_record


def test_header_only_is_an_empty_batch(tmp_path: Path) -> None:
    path = tmp_path / "invoices.csv"
    path.write_text(f"{HEADER}\n\n", encoding="utf-8")
    assert read_csv(path, "invoice") == ()
