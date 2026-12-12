import json
from dataclasses import fields
from datetime import date
from importlib.resources import files
from typing import cast

import duckdb

from .domain import (
    Cell,
    InputError,
    IntegrityError,
    ReconciliationResult,
    Settings,
    SourceRow,
    Table,
)

DEFAULT_SETTINGS = Settings()


def reconcile(
    invoices: tuple[SourceRow, ...],
    payments: tuple[SourceRow, ...],
    settings: Settings = DEFAULT_SETTINGS,
    *,
    candidate_limit: int | None = None,
) -> ReconciliationResult:
    """Return stable, audited output tables from two validated source batches."""
    with duckdb.connect(config={"threads": "1"}) as db:
        _stage(db, invoices + payments)
        db.execute("CREATE TEMP TABLE settlements AS " + _sql("settlements"))
        db.execute(_sql("outcomes"))
        _stage_candidates(db, settings, candidate_limit)
        db.execute(_sql("audit"))
        _verify(db)
        db.execute(_sql("reports"))
        return ReconciliationResult(
            summary=_table(db, "SELECT * FROM summary_report ORDER BY metric"),
            control_totals=_table(
                db, "SELECT * FROM financial_controls ORDER BY record_kind, currency NULLS LAST"
            ),
            matches=_table(
                db, "SELECT * FROM matches_report ORDER BY invoice_source_row, payment_source_row"
            ),
            invoice_status=_table(db, "SELECT * FROM invoice_status_report ORDER BY source_row"),
            exceptions=_table(
                db, "SELECT * FROM exceptions_report ORDER BY record_kind, source_row"
            ),
            review_candidates=_table(
                db,
                "SELECT * FROM candidates_report ORDER BY payment_source_row, invoice_source_row",
            ),
        )


def explain_settlements(invoices: tuple[SourceRow, ...], payments: tuple[SourceRow, ...]) -> str:
    """Profile the same settlement SQL used in a reconciliation run."""
    with duckdb.connect(config={"threads": "1"}) as db:
        _stage(db, invoices + payments)
        return "\n".join(
            plan for _, plan in db.execute("EXPLAIN ANALYZE " + _sql("settlements")).fetchall()
        )


def _sql(name: str) -> str:
    return files("reconcile_engine").joinpath("queries", f"{name}.sql").read_text(encoding="utf-8")


def _stage(db: duckdb.DuckDBPyConnection, rows: tuple[SourceRow, ...]) -> None:
    columns = tuple(field.name for field in fields(SourceRow))
    payload = json.dumps(
        [{name: getattr(row, name) for name in columns} for row in rows],
        default=date.isoformat,
        ensure_ascii=False,
        separators=(",", ":"),
    )
    db.execute(_sql("stage"), {"rows": payload})
    db.execute(_sql("identifiers"))
    db.execute(_sql("routes"))


def _verify(db: duckdb.DuckDBPyConnection) -> None:
    failure = db.execute(_sql("checks")).fetchone()
    if failure is not None:
        check_name, key = failure
        raise IntegrityError(f"{check_name} failed for {key}")


def _stage_candidates(db: duckdb.DuckDBPyConnection, settings: Settings, limit: int | None) -> None:
    # Bound the join before computing window counts, since common amounts can fan out.
    parameters = {"review_window_days": settings.review_window_days}
    query = _sql("candidates")
    if limit is not None:
        parameters["candidate_limit"] = limit + 1
        query = query.replace("-- workspace limit", "LIMIT $candidate_limit")
    result = db.execute("CREATE TEMP TABLE review_candidates AS " + query, parameters).fetchone()
    if limit is not None and result is not None and result[0] > limit:
        raise InputError("Candidate count exceeds the workspace limit. Narrow the review window.")


def _table(db: duckdb.DuckDBPyConnection, query: str) -> Table:
    result = db.execute(query)
    columns = tuple(column[0] for column in result.description)
    return Table(columns, tuple(cast("list[tuple[Cell, ...]]", result.fetchall())))
