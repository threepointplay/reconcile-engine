from pathlib import Path
from typing import Annotated

import duckdb
import typer
from jinja2 import TemplateError

from .domain import MAX_REVIEW_WINDOW_DAYS, InputError, IntegrityError, Settings
from .engine import DEFAULT_SETTINGS, reconcile
from .ingestion import read_csv
from .reporting import REPORT_FILENAMES, write_reports

app = typer.Typer(no_args_is_help=True, add_completion=False, pretty_exceptions_enable=False)


@app.callback()
def main() -> None:
    """Reconcile invoice and payment CSVs with auditable financial controls."""


@app.command()
def run(
    invoices: Annotated[Path, typer.Option(help="Invoice CSV file.")],
    payments: Annotated[Path, typer.Option(help="Payment CSV file.")],
    output: Annotated[Path, typer.Option(help="Directory for CSV and HTML reports.")],
    review_window_days: Annotated[
        int,
        typer.Option(
            help="Maximum absolute date difference for review candidates.",
            min=0,
            max=MAX_REVIEW_WINDOW_DAYS,
        ),
    ] = DEFAULT_SETTINGS.review_window_days,
) -> None:
    """Validate, reconcile, and generate the report set."""
    try:
        settings = Settings(review_window_days)
        inputs = {invoices.resolve(), payments.resolve()}
        if any((output / name).resolve() in inputs for name in REPORT_FILENAMES):
            raise InputError("A report destination overlaps an input file.")
        result = reconcile(read_csv(invoices, "invoice"), read_csv(payments, "payment"), settings)
        write_reports(result, output)
    except (ValueError, IntegrityError, OSError, duckdb.Error, TemplateError) as exc:
        typer.echo(f"Reconciliation failed: {exc}", err=True)
        raise typer.Exit(code=1) from exc
    typer.echo(
        f"Reports written to {output}. Integrity checks passed. "
        f"{len(result.matches.rows)} confirmed payment links, "
        f"{len(result.exceptions.rows)} exception records."
    )
