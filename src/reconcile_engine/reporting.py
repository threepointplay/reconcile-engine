import csv
import json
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
AI_CSV = "ai_review.csv"


def write_reports(
    result: ReconciliationResult,
    output: Path,
    *,
    ai_review: Table | None = None,
    protected_inputs: frozenset[Path] = frozenset(),
) -> None:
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
        ai_path = output / AI_CSV
        if ai_review is not None and protected_inputs and ai_path.resolve() in protected_inputs:
            raise OSError("The AI review report destination overlaps an input file.")
        stale_advisory = (
            ai_review is None
            and (ai_path.is_file() or ai_path.is_symlink())
            and _has_advisory_link(output / "report.html")
            and (not protected_inputs or ai_path.resolve() not in protected_inputs)
        )
        managed = REPORT_FILENAMES
        if ai_review is not None or stale_advisory:
            managed = (*REPORT_FILENAMES[:-1], AI_CSV, "report.html")
        for filename in managed:
            destination = output / filename
            if destination.exists() and not destination.is_file():
                raise OSError(f"Report destination is not a file: {destination}")
            if destination.is_symlink() or destination.is_file():
                shutil.copy2(destination, previous / filename, follow_symlinks=False)

        for name in CSV_REPORTS:
            _write_csv(getattr(result, name), staging / f"{name}.csv")
        if ai_review is not None:
            _write_csv(ai_review, staging / AI_CSV, escape_formulas=True)
        (staging / "report.html").write_text(
            _render_html(result, ai_review), encoding="utf-8", newline="\n"
        )

        replaced = []
        try:
            # Publish the HTML last so it points to the completed set.
            for filename in managed:
                if filename == AI_CSV and stale_advisory:
                    (output / filename).unlink()
                else:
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


def _has_advisory_link(html: Path) -> bool:
    if not html.is_file() or html.is_symlink():
        return False
    with html.open("rb") as file:
        return b'href="ai_review.csv"' in file.read(8192)


def _write_csv(table: Table, path: Path, *, escape_formulas: bool = False) -> None:
    with path.open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file, lineterminator="\r\n")
        writer.writerow(table.columns)
        if escape_formulas:
            writer.writerows(
                [
                    "'" + value
                    if isinstance(value, str) and value.lstrip().startswith(("=", "+", "-", "@"))
                    else value
                    for value in row
                ]
                for row in table.rows
            )
        else:
            writer.writerows(table.rows)


def _render_html(result: ReconciliationResult, ai_review: Table | None = None) -> str:
    environment = Environment(
        loader=PackageLoader("reconcile_engine"),
        autoescape=select_autoescape(["html"]),
        undefined=StrictUndefined,
        trim_blocks=True,
        lstrip_blocks=True,
    )
    environment.filters["money"] = _format_minor
    environment.filters["review_evidence"] = _parse_evidence
    categories = Counter(str(row["category"]) for row in result.exceptions.records())
    ai_categories = (
        Counter(str(row["status"]) for row in ai_review.records() if row["rank"] in (None, 1))
        if ai_review is not None
        else None
    )
    return environment.get_template("report.html").render(
        summary={row["metric"]: row["count"] for row in result.summary.records()},
        controls=result.control_totals.records(),
        invoices=result.invoice_status.records(limit=8),
        matches=result.matches.records(limit=8),
        exceptions=result.exceptions.records(limit=10),
        categories=sorted(categories.items()),
        ai_categories=ai_categories,
        ai_reviews=ai_review.records(limit=10) if ai_review is not None else [],
    )


def _parse_evidence(value: str | None) -> object:
    return json.loads(value) if value else []


def _format_minor(value: int | None) -> str:
    if value is None:
        return "—"
    whole, cents = divmod(abs(value), 100)
    sign = "-" if value < 0 else ""
    return f"{sign}{whole:,}.{cents:02d}"
