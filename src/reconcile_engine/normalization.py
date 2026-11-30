import re
from datetime import date
from decimal import Decimal

CURRENCIES = frozenset({"CAD", "USD"})
MAX_AMOUNT = Decimal("92233720368547758.07")
PLAIN_DECIMAL = re.compile(r"[+-]?[0-9]+(?:\.[0-9]+)?")
ISO_DATE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}")


def identifier_key(value: str | None) -> str | None:
    return (value or "").strip().casefold() or None


def currency_code(value: str | None) -> str | None:
    return (value or "").strip().upper() or None


def parse_date(value: str | None) -> date:
    cleaned = (value or "").strip()
    if not ISO_DATE.fullmatch(cleaned):
        raise ValueError("must be a date in YYYY-MM-DD format")
    try:
        return date.fromisoformat(cleaned)
    except ValueError as exc:
        raise ValueError("must be a valid calendar date") from exc


def parse_minor_units(value: str | None) -> int:
    """Parse a signed value exactly so rejected zero and negative rows can be totaled."""
    cleaned = (value or "").strip()
    if not PLAIN_DECIMAL.fullmatch(cleaned):
        raise ValueError("must be a plain decimal number")
    if len(cleaned.partition(".")[2]) > 2:
        raise ValueError("must have at most two decimal places")
    amount = Decimal(cleaned)
    if amount.copy_abs() > MAX_AMOUNT:
        raise ValueError("exceeds the supported minor-unit range")
    numerator, denominator = amount.as_integer_ratio()
    return numerator * 100 // denominator
