from dataclasses import dataclass
from datetime import date
from typing import Literal

type RecordKind = Literal["invoice", "payment"]
type Cell = str | int | date | None
MAX_REVIEW_WINDOW_DAYS = date.max.toordinal() - 1


@dataclass(frozen=True, slots=True)
class SourceRow:
    record_kind: RecordKind
    source_file: str
    source_row: int
    record_id: str | None
    identifier: str | None
    invoice_reference: str | None
    reference_key: str | None
    customer_id: str | None
    customer_key: str | None
    event_date: date | None
    raw_currency: str | None
    currency: str | None
    raw_amount: str | None
    amount_minor: int | None
    validation_error: str | None
    raw_record: str


@dataclass(frozen=True, slots=True)
class Settings:
    review_window_days: int = 7

    def __post_init__(self) -> None:
        if not 0 <= self.review_window_days <= MAX_REVIEW_WINDOW_DAYS:
            raise ValueError(f"Review window must be between 0 and {MAX_REVIEW_WINDOW_DAYS} days.")


@dataclass(frozen=True, slots=True)
class Table:
    columns: tuple[str, ...]
    rows: tuple[tuple[Cell, ...], ...]

    def records(self, limit: int | None = None) -> list[dict[str, Cell]]:
        return [dict(zip(self.columns, row, strict=True)) for row in self.rows[:limit]]


@dataclass(frozen=True, slots=True)
class ReconciliationResult:
    summary: Table
    control_totals: Table
    matches: Table
    invoice_status: Table
    exceptions: Table
    review_candidates: Table


class InputError(ValueError):
    """The input file cannot be imported as an auditable batch."""


class IntegrityError(RuntimeError):
    """A reconciliation invariant failed."""
