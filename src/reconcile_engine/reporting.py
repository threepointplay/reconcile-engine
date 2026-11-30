import csv
import shutil
from collections import Counter
from contextlib import ExitStack
from pathlib import Path

from jinja2 import Environment, PackageLoader, StrictUndefined, select_autoescape

from .domain import ReconciliationResult, Table

CSV_REPORTS = (
    "summary",
    "control_totals",
    "matches",
    "invoice_status",
    "exceptions",
    "review_candidates",
)
REPORT_FILENAMES = (*(f"{report}.csv" for report in CSV_REPORTS), "report.html")


def write_reports(result: ReconciliationResult, output: Path) -> None:
    """Render the complete report set before replacing any destination files."""
    output.mkdir(parents=True, exist_ok=True)
    staging = output / ".reconcile-staging"
    # Creating the directory also prevents two runs from publishing to the same output.
    try:
        staging.mkdir()
    except FileExistsError as exc:
        raise OSError(f"Report staging directory already exists: {staging}") from exc

    with ExitStack() as cleanup:
        cleanup.callback(shutil.rmtree, staging)
        previous = staging / "previous"
        previous.mkdir()
        for filename in REPORT_FILENAMES:
            destination = output / filename
            if destination.exists() and not destination.is_file():
                raise OSError(f"Report destination is not a file: {destination}")
            if destination.is_symlink() or destination.is_file():
                shutil.copy2(destination, previous / filename, follow_symlinks=False)

        for name in CSV_REPORTS:
            _write_csv(getattr(result, name), staging / f"{name}.csv")
        (staging / "report.html").write_text(_render_html(result), encoding="utf-8", newline="\n")

        replaced = []
        try:
            for filename in REPORT_FILENAMES:
                (staging / filename).replace(output / filename)
                replaced.append(filename)
        except OSError:
            try:
                for filename in reversed(replaced):
                    backup = previous / filename
                    if backup.exists() or backup.is_symlink():
                        backup.replace(output / filename)
                    else:
                        (output / filename).unlink()
            except OSError as exc:
                cleanup.pop_all()
                raise OSError(f"Report rollback failed. Backups remain in {previous}.") from exc
            raise


def _write_csv(table: Table, path: Path) -> None:
    with path.open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file, lineterminator="\r\n")
        writer.writerow(table.columns)
        writer.writerows(table.rows)


def _render_html(result: ReconciliationResult) -> str:
    environment = Environment(
        loader=PackageLoader("reconcile_engine"),
        autoescape=select_autoescape(["html"]),
        undefined=StrictUndefined,
        trim_blocks=True,
        lstrip_blocks=True,
    )
    environment.filters["money"] = _format_minor
    categories = Counter(str(row["category"]) for row in result.exceptions.records())
    return environment.get_template("report.html").render(
        summary={row["metric"]: row["count"] for row in result.summary.records()},
        controls=result.control_totals.records(),
        invoices=result.invoice_status.records(limit=8),
        matches=result.matches.records(limit=8),
        exceptions=result.exceptions.records(limit=10),
        categories=sorted(categories.items()),
    )


def _format_minor(value: int | None) -> str:
    if value is None:
        return "—"
    whole, cents = divmod(abs(value), 100)
    sign = "-" if value < 0 else ""
    return f"{sign}{whole:,}.{cents:02d}"
