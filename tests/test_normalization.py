from decimal import localcontext

import pytest

from reconcile_engine.normalization import identifier_key, parse_minor_units


@pytest.mark.parametrize(
    ("raw", "expected"),
    [("  INV-001\t", "inv-001"), (" Ab / 01 ", "ab / 01"), ("\t ", None), (None, None)],
)
def test_identifier_normalization(raw: str | None, expected: str | None) -> None:
    assert identifier_key(raw) == expected


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        (" 0001.20 ", 120),
        ("+25", 2500),
        ("-1.01", -101),
        ("92233720368547758.07", 2**63 - 1),
    ],
)
def test_money_is_exact_even_with_low_decimal_context(raw: str, expected: int) -> None:
    with localcontext() as context:
        context.prec = 2
        assert parse_minor_units(raw) == expected


@pytest.mark.parametrize(
    ("raw", "message"),
    [
        ("1.000", "two decimal places"),
        ("1e2", "plain decimal"),
        ("NaN", "plain decimal"),
        ("1,200", "plain decimal"),
        ("92233720368547758.08", "supported minor-unit range"),
    ],
)
def test_money_rejects_excess_precision_and_non_plain_values(raw: str, message: str) -> None:
    with pytest.raises(ValueError, match=message):
        parse_minor_units(raw)
