import csv
import io
import itertools
import json
from collections.abc import Iterable, Iterator
from pathlib import Path

from .domain import InputError, RecordKind, SourceRow
from .normalization import (
    CURRENCIES,
    currency_code,
    identifier_key,
    parse_date,
    parse_minor_units,
)


def read_csv(path: Path, kind: RecordKind) -> tuple[SourceRow, ...]:
    """Read a UTF-8 CSV and keep each logical record's starting physical line."""
    try:
        with path.open(encoding="utf-8-sig", newline="") as file:
            return tuple(_read_rows(file, str(path), kind))
    except (OSError, UnicodeError, csv.Error) as exc:
        raise InputError(f"{path}: cannot read CSV: {exc}") from exc


def read_csv_bytes(
    payload: bytes, source: str, kind: RecordKind, max_records: int
) -> tuple[SourceRow, ...]:
    """Use the CLI parser with stable logical provenance and a workspace record bound."""
    try:
        decoded = payload.decode("utf-8-sig")
        if "\x00" in decoded:
            raise InputError(f"{source}: CSV contains a NUL character")
        with io.StringIO(decoded, newline="") as file:
            rows = tuple(itertools.islice(_read_rows(file, source, kind), max_records + 1))
    except (UnicodeError, csv.Error) as exc:
        raise InputError(f"{source}: cannot read CSV") from exc
    if len(rows) > max_records:
        raise InputError(f"{source}: exceeds the workspace limit of {max_records} records")
    return rows


def _read_rows(lines: Iterable[str], source: str, kind: RecordKind) -> Iterator[SourceRow]:
    reader = csv.reader(lines, strict=True)
    headers = next(reader, None)
    if not headers:
        raise InputError(f"{source}: empty CSV or missing header")
    if any(not header.strip() for header in headers) or len(set(headers)) != len(headers):
        raise InputError(f"{source}: CSV headers must be nonblank and unique")

    id_field = f"{kind}_id"
    date_field = f"{kind}_date"
    required = {id_field, date_field, "amount", "currency"}
    required.add("customer_id" if kind == "invoice" else "invoice_reference")
    missing = required.difference(headers)
    if missing:
        raise InputError(f"{source}: missing required columns: {', '.join(sorted(missing))}")

    while True:
        line = reader.line_num + 1
        try:
            values = next(reader)
        except StopIteration:
            return
        except csv.Error as exc:
            raise InputError(f"{source}:{line}: malformed CSV: {exc}") from exc
        if values:
            fields = dict(zip(headers, values, strict=False))
            yield _validate(
                fields, values[len(headers) :], len(values) == len(headers), source, line, kind
            )


def _validate(
    fields: dict[str, str],
    extras: list[str],
    correct_width: bool,
    source: str,
    line: int,
    kind: RecordKind,
) -> SourceRow:
    errors = [] if correct_width else ["row has a different field count than the header"]
    record_id = fields.get(f"{kind}_id")
    identifier = identifier_key(record_id)
    customer_id = fields.get("customer_id")
    customer_key = identifier_key(customer_id)
    reference = fields.get("invoice_reference") if kind == "payment" else None
    raw_currency = fields.get("currency")
    currency = currency_code(raw_currency)
    raw_amount = fields.get("amount")

    if identifier is None:
        errors.append(f"{kind}_id is required")
    if kind == "invoice" and customer_key is None:
        errors.append("customer_id is required")
    if currency not in CURRENCIES:
        errors.append("currency must be CAD or USD")

    date_field = f"{kind}_date"
    try:
        event_date = parse_date(fields.get(date_field))
    except ValueError as exc:
        event_date = None
        errors.append(f"{date_field} {exc}")

    try:
        minor = parse_minor_units(raw_amount)
        if minor <= 0:
            errors.append("amount must be positive")
    except ValueError as exc:
        minor = None
        errors.append(f"amount {exc}")

    raw_record = json.dumps({"fields": fields, "extra_fields": extras}, ensure_ascii=False)
    return SourceRow(
        record_kind=kind,
        source_file=source,
        source_row=line,
        record_id=record_id,
        identifier=identifier,
        invoice_reference=reference,
        reference_key=identifier_key(reference),
        customer_id=customer_id,
        customer_key=customer_key,
        event_date=event_date,
        raw_currency=raw_currency,
        currency=currency,
        raw_amount=raw_amount,
        amount_minor=minor if currency in CURRENCIES else None,
        validation_error="; ".join(errors) if errors else None,
        raw_record=raw_record,
    )
