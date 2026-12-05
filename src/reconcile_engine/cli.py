from pathlib import Path
from typing import Annotated

import duckdb
import typer
from jinja2 import TemplateError

from .ai_provider import ChatCompletionsProvider
from .ai_review import DEFAULT_MAX_REQUESTS, analyze, review_cases, review_table
from .domain import MAX_REVIEW_WINDOW_DAYS, InputError, IntegrityError, Settings
from .engine import DEFAULT_SETTINGS, reconcile
from .ingestion import read_csv
from .reporting import AI_CSV, REPORT_FILENAMES, write_reports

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
    ai_review: Annotated[
        bool,
        typer.Option("--ai-review", help="Send evidence to the configured AI review provider."),
    ] = False,
    ai_max_requests: Annotated[
        int, typer.Option(min=0, max=500, help="Maximum AI requests for this run.")
    ] = DEFAULT_MAX_REQUESTS,
) -> None:
    """Validate, reconcile, and generate the report set."""
    try:
        settings = Settings(review_window_days)
        inputs = {invoices.resolve(), payments.resolve()}
        filenames = (*REPORT_FILENAMES, AI_CSV) if ai_review else REPORT_FILENAMES
        if any((output / name).resolve() in inputs for name in filenames):
            raise InputError("A report destination overlaps an input file.")
        invoice_rows = read_csv(invoices, "invoice")
        payment_rows = read_csv(payments, "payment")
        result = reconcile(invoice_rows, payment_rows, settings)
        advisory = None
        if ai_review:
            provider = None
            if ai_max_requests:
                try:
                    provider = ChatCompletionsProvider.from_env()
                except ValueError:
                    typer.echo(
                        "AI review provider unavailable. Check RECONCILE_AI_* settings.", err=True
                    )
            assessments = analyze(
                review_cases(result, invoice_rows, payment_rows), provider, ai_max_requests
            )
            advisory = review_table(assessments)
            unavailable = sum(item.status == "unavailable" for item in assessments)
            if unavailable:
                typer.echo(f"AI analysis unavailable for {unavailable} payment(s).", err=True)
        write_reports(result, output, ai_review=advisory, protected_inputs=frozenset(inputs))
    except (ValueError, IntegrityError, OSError, duckdb.Error, TemplateError) as exc:
        typer.echo(f"Reconciliation failed: {exc}", err=True)
        raise typer.Exit(code=1) from exc
    typer.echo(
        f"Reports written to {output}. Integrity checks passed. "
        f"{len(result.matches.rows)} confirmed payment links, "
        f"{len(result.exceptions.rows)} exception records."
    )
