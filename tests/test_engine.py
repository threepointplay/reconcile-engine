import json
from collections import Counter
from pathlib import Path

import pytest

from reconcile_engine import engine
from reconcile_engine.domain import IntegrityError, Settings, SourceRow
from reconcile_engine.engine import reconcile
from reconcile_engine.ingestion import read_csv

EXAMPLES = Path(__file__).resolve().parents[1] / "examples"
INVOICE_HEADER = "invoice_id,customer_id,invoice_date,amount,currency"
PAYMENT_HEADER = "payment_id,invoice_reference,payment_date,amount,currency,customer_id"


@pytest.fixture(scope="module")
def demo() -> tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]]:
    return read_csv(EXAMPLES / "invoices.csv", "invoice"), read_csv(
        EXAMPLES / "payments.csv", "payment"
    )


def test_demonstration_settlement_balances_and_provenance(
    demo: tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]],
) -> None:
    result = reconcile(*demo)
    invoices = {row["invoice_id"]: row for row in result.invoice_status.records()}
    assert invoices["SYN-1001"]["status"] == "settled"
    assert invoices["SYN-1002"]["status"] == "partial"
    assert invoices["SYN-1002"]["confirmed_payment_minor"] == 10000
    assert invoices["SYN-1002"]["outstanding_minor"] == 15000
    assert invoices["SYN-1003"]["linked_payment_count"] == 2
    assert invoices["SYN-1003"]["confirmed_payment_minor"] == 100000
    assert invoices["SYN-1003"]["outstanding_minor"] == 0
    assert invoices["SYN-1004"]["status"] == "overpaid"
    assert invoices["SYN-1004"]["linked_payment_minor"] == 9500
    assert invoices["SYN-1004"]["confirmed_payment_minor"] == 0
    assert invoices["SYN-1004"]["outstanding_minor"] is None
    assert invoices["SYN-1004"]["overpayment_minor"] == 1500
    assert invoices["SYN-1005"]["outstanding_minor"] == 6000
    assert invoices["SYN-1009"]["status"] == "unmatched"
    assert "SYN-1006" not in invoices
    matches = {row["payment_id"]: row for row in result.matches.records()}
    assert {key: row["matching_rule"] for key, row in matches.items()} == {
        "DEMO-P01": "exact_reference",
        "DEMO-P02": "partial_reference",
        "DEMO-P03": "split_reference",
        "DEMO-P04": "split_reference",
        "DEMO-P09": "exact_reference",
    }
    assert matches["DEMO-P09"]["invoice_reference"] == " syn-1007 "
    assert matches["DEMO-P09"]["invoice_source_file"] == str(EXAMPLES / "invoices.csv")
    assert matches["DEMO-P09"]["invoice_source_row"] == 9
    assert matches["DEMO-P09"]["payment_source_row"] == 11


def test_exception_categories_and_duplicate_rows(
    demo: tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]],
) -> None:
    result = reconcile(*demo)
    exceptions = result.exceptions.records()
    assert Counter(row["category"] for row in exceptions) == {
        "ambiguous_candidates": 1,
        "ambiguous_invoice_reference": 2,
        "conflicting_invoice_id": 2,
        "conflicting_payment_id": 2,
        "currency_mismatch": 1,
        "duplicate_invoice_id": 2,
        "duplicate_payment_id": 2,
        "invalid_invoice_record": 1,
        "invalid_record": 5,
        "invalid_reference": 1,
        "missing_reference": 1,
        "normalization_collision": 2,
        "overpaid_invoice": 1,
        "overpaid_payment": 2,
        "partial_invoice": 1,
        "review_candidate": 1,
        "unmatched_invoice": 6,
    }
    duplicate_rows = [row for row in exceptions if row["record_id"] == "DEMO-P07"]
    assert [(row["source_row"], row["amount_minor"]) for row in duplicate_rows] == [
        (8, 6000),
        (9, 6000),
    ]
    collisions = [row for row in exceptions if row["category"] == "normalization_collision"]
    assert {row["record_id"] for row in collisions} == {"SYN-1008", "syn-1008 "}
    assert {row["normalized_id"] for row in collisions} == {"syn-1008"}
    invalid_precision = next(row for row in exceptions if row["record_id"] == "DEMO-P17")
    assert invalid_precision["raw_amount"] == "12.345"
    assert invalid_precision["amount_minor"] is None


def test_conservation_by_currency_and_record_identity(
    demo: tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]],
) -> None:
    result = reconcile(*demo)
    controls = {
        (row["record_kind"], row["currency"]): row for row in result.control_totals.records()
    }
    for key, expected in {
        ("payment", "CAD"): (179700, 168700, -1000, 12000, 122000, 46700, 1),
        ("payment", "USD"): (30235, 25935, 0, 4300, 11235, 14700, 1),
        ("payment", "EUR"): (None, 0, 0, 0, 0, 0, 1),
        ("invoice", "CAD"): (214700, 176000, 5500, 33200, None, None, 0),
        ("invoice", "USD"): (54435, 48935, 0, 5500, None, None, 0),
    }.items():
        assert (
            tuple(
                controls[key][field]
                for field in (
                    "raw_minor",
                    "accepted_minor",
                    "invalid_minor",
                    "duplicate_minor",
                    "confirmed_minor",
                    "unresolved_minor",
                    "raw_unquantified_records",
                )
            )
            == expected
        )

    payment_coverage = Counter(row["payment_source_row"] for row in result.matches.records())
    payment_coverage.update(
        row["source_row"] for row in result.exceptions.records() if row["record_kind"] == "payment"
    )
    assert payment_coverage == Counter(row.source_row for row in demo[1])
    invoice_coverage = Counter(row["source_row"] for row in result.invoice_status.records())
    invoice_coverage.update(
        row["source_row"]
        for row in result.exceptions.records()
        if row["record_kind"] == "invoice"
        and row["category"]
        in {
            "invalid_record",
            "duplicate_invoice_id",
            "conflicting_invoice_id",
            "normalization_collision",
        }
    )
    assert invoice_coverage == Counter(row.source_row for row in demo[0])
    assert reconcile(*demo) == result


def test_review_candidate_counts_and_isolation_from_confirmed_links(
    demo: tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]],
) -> None:
    result = reconcile(*demo)
    assert [
        (row["payment_id"], row["invoice_id"], row["date_distance_days"], row["candidate_count"])
        for row in result.review_candidates.records()
    ] == [
        ("DEMO-P11", "SYN-1010", 1, 2),
        ("DEMO-P11", "SYN-1011", 2, 2),
        ("DEMO-P16", "SYN-1015", 1, 1),
    ]
    narrowed = reconcile(*demo, Settings(1))
    assert len(narrowed.review_candidates.rows) == 2
    assert narrowed.matches == result.matches
    assert narrowed.control_totals == result.control_totals
    assert not reconcile(*demo, Settings(0)).review_candidates.rows


def _batch(
    path: Path, invoices: str, payments: str
) -> tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]]:
    invoice_path, payment_path = path / "invoices.csv", path / "payments.csv"
    invoice_path.write_text(f"{INVOICE_HEADER}\n{invoices}", encoding="utf-8")
    payment_path.write_text(f"{PAYMENT_HEADER}\n{payments}", encoding="utf-8")
    return read_csv(invoice_path, "invoice"), read_csv(payment_path, "payment")


def test_reference_rules_preserve_punctuation_and_zeroes_and_block_invalid_duplicate(
    tmp_path: Path,
) -> None:
    inputs = _batch(
        tmp_path,
        "A-001,C,2025-01-01,10,CAD\nA-1,C,2025-01-01,10,CAD\n a-1 ,C,invalid,10,CAD\n",
        "P1,A-001,2025-01-01,5,CAD,C\nP2,A-001,2025-01-01,5,CAD,C\n"
        "P3,A001,2025-01-01,10,CAD,C\nP4,A-1,2025-01-01,10,CAD,C\n",
    )
    result = reconcile(*inputs)
    assert [row["payment_id"] for row in result.matches.records()] == ["P1", "P2"]
    payment_exceptions = {
        row["record_id"]: row["category"]
        for row in result.exceptions.records()
        if row["record_kind"] == "payment"
    }
    assert payment_exceptions == {"P3": "invalid_reference", "P4": "ambiguous_invoice_reference"}


def test_optional_customer_narrows_review_and_never_promotes_an_orphan(tmp_path: Path) -> None:
    inputs = _batch(
        tmp_path,
        "I1,C1,2025-01-01,10,CAD\nI2,C2,2025-01-01,10,CAD\n"
        "I3,C1,2025-01-01,10,USD\nI4,C1,2025-01-01,11,CAD\n",
        "P1,,2025-01-01,10,CAD, c1 \nP2,ORPHAN,2025-01-01,10,CAD,C1\n",
    )
    result = reconcile(*inputs)
    (candidate,) = result.review_candidates.records()
    assert (candidate["payment_id"], candidate["invoice_id"]) == ("P1", "I1")
    assert not result.matches.rows


def test_explicit_reference_cannot_override_a_customer_contradiction(tmp_path: Path) -> None:
    inputs = _batch(
        tmp_path,
        "I1,Company A,2025-01-01,10,CAD\n",
        "P1, i1 ,2025-01-01,10,CAD,Company B\n",
    )
    result = reconcile(*inputs)

    assert not result.matches.rows
    assert not result.review_candidates.rows
    (invoice,) = result.invoice_status.records()
    assert (invoice["status"], invoice["outstanding_minor"]) == ("unmatched", 1000)
    mismatch = next(row for row in result.exceptions.records() if row["record_id"] == "P1")
    assert mismatch["category"] == "customer_mismatch"
    assert mismatch["related_invoice_id"] == "I1"
    assert mismatch["invoice_reference"] == " i1 "
    raw = mismatch["raw_record"]
    assert isinstance(raw, str)
    assert json.loads(raw)["fields"]["customer_id"] == "Company B"


@pytest.mark.parametrize(
    ("second_amount", "status", "confirmed", "outstanding", "unresolved"),
    [
        (2, "partial", 600, 400, 1000),
        (6, "settled", 1000, 0, 1000),
        (7, "overpaid", 0, None, 2100),
    ],
)
def test_customer_contradictions_are_excluded_from_explicit_payment_groups(
    tmp_path: Path,
    second_amount: int,
    status: str,
    confirmed: int,
    outstanding: int | None,
    unresolved: int,
) -> None:
    inputs = _batch(
        tmp_path,
        "I1,Straße,2025-01-01,10,CAD\n",
        "P1,I1,2025-01-01,4,CAD, STRASSE \n"
        f"P2,I1,2025-01-01,{second_amount},CAD,\n"
        "P3,I1,2025-01-01,10,CAD,Other\n",
    )
    result = reconcile(*inputs)

    (invoice,) = result.invoice_status.records()
    assert invoice["status"] == status
    assert invoice["linked_payment_count"] == 2
    assert invoice["linked_payment_minor"] == (4 + second_amount) * 100
    assert invoice["confirmed_payment_minor"] == confirmed
    assert invoice["outstanding_minor"] == outstanding
    (control,) = [row for row in result.control_totals.records() if row["record_kind"] == "payment"]
    assert (control["confirmed_minor"], control["unresolved_minor"]) == (confirmed, unresolved)
    exceptions = {
        row["record_id"]: row["category"]
        for row in result.exceptions.records()
        if row["record_kind"] == "payment"
    }
    assert exceptions == (
        {"P1": "overpaid_payment", "P2": "overpaid_payment", "P3": "customer_mismatch"}
        if status == "overpaid"
        else {"P3": "customer_mismatch"}
    )


def test_overpaid_group_quarantines_even_individually_exact_payment(tmp_path: Path) -> None:
    inputs = _batch(
        tmp_path,
        "I1,C1,2025-01-01,10,CAD\n",
        "P1,I1,2025-01-01,10,CAD,C1\nP2,I1,2025-01-01,1,CAD,C1\n",
    )
    result = reconcile(*inputs)
    assert not result.matches.rows
    assert result.invoice_status.records()[0]["overpayment_minor"] == 100
    assert result.control_totals.records()[1]["unresolved_minor"] == 1100


def test_large_integer_staging_and_aggregation_never_narrow_to_float_or_bigint(
    tmp_path: Path,
) -> None:
    inputs = _batch(
        tmp_path,
        "I1,C1,2025-01-01,92233720368547758.07,USD\nI2,C1,2025-01-01,92233720368547758.07,USD\n",
        "P1,I1,2025-01-01,92233720368547758.07,USD,C1\n"
        "P2,I2,2025-01-01,92233720368547758.07,USD,C1\n"
        "P3,,2025-01-01,unquantifiable,USD,C1\n",
    )
    result = reconcile(*inputs)
    assert [row["confirmed_payment_minor"] for row in result.matches.records()] == [2**63 - 1] * 2
    assert result.control_totals.records()[1]["confirmed_minor"] == 2 * (2**63 - 1)


def test_empty_batch_still_returns_schema_and_zero_summary() -> None:
    result = reconcile((), ())
    assert all(row["count"] == 0 for row in result.summary.records())
    for table in (result.invoice_status, result.control_totals, result.exceptions, result.matches):
        assert table.columns and not table.rows


@pytest.mark.parametrize(
    ("invoice_csv", "payment_csv", "category"),
    [
        ("I,C,2025-01-01,1,CAD\n", "", "unmatched_invoice"),
        ("", "P,I,2025-01-01,1,CAD,C\n", "invalid_reference"),
    ],
)
def test_one_sided_batch(tmp_path: Path, invoice_csv: str, payment_csv: str, category: str) -> None:
    result = reconcile(*_batch(tmp_path, invoice_csv, payment_csv))
    assert [row["category"] for row in result.exceptions.records()] == [category]


@pytest.mark.parametrize("fault", ["duplicates", "wrong_amount"])
def test_sql_integrity_checks_fail_closed_on_corrupted_allocations(
    demo: tuple[tuple[SourceRow, ...], tuple[SourceRow, ...]],
    monkeypatch: pytest.MonkeyPatch,
    fault: str,
) -> None:
    original = engine._sql

    def corrupted(name: str) -> str:
        sql = original(name)
        if name != "outcomes":
            return sql
        if fault == "wrong_amount":
            return sql.replace("    r.payment_minor,", "    r.payment_minor + 1 AS payment_minor,")
        return sql.replace("VIEW confirmed_links AS", "VIEW uncorrupted_links AS").replace(
            "CREATE TEMP VIEW unresolved_payments AS",
            "CREATE TEMP VIEW confirmed_links AS SELECT * FROM uncorrupted_links "
            "UNION ALL SELECT * FROM uncorrupted_links;\nCREATE TEMP VIEW unresolved_payments AS",
        )

    monkeypatch.setattr(engine, "_sql", corrupted)
    with pytest.raises(IntegrityError):
        reconcile(*demo)
