"""Generate deterministic CSVs and time the same pipeline the CLI runs."""

import argparse
import csv
import os
import platform
import sys
from pathlib import Path
from statistics import median
from tempfile import TemporaryDirectory
from time import perf_counter

import duckdb

from reconcile_engine.engine import explain_settlements, reconcile
from reconcile_engine.ingestion import read_csv

# Each entry is one export row: payment suffix, reference mode, percent of invoice.
PAYMENT_PATTERNS = (
    (("A", "invoice", 100),),
    (("A", "invoice", 40),),
    (("A", "invoice", 60), ("B", "invoice", 40)),
    (("A", "invoice", 60), ("B", "invoice", 50)),
    (),
    (("A", "orphan", 100),),
    (("A", "invoice", 100), ("A", "invoice", 100)),
    (("A", "missing", 100),),
)


def generate(directory: Path, invoice_count: int) -> tuple[Path, Path]:
    invoice_path, payment_path = directory / "invoices.csv", directory / "payments.csv"
    with (
        invoice_path.open("w", encoding="utf-8", newline="") as invoice_file,
        payment_path.open("w", encoding="utf-8", newline="") as payment_file,
    ):
        invoices, payments = csv.writer(invoice_file), csv.writer(payment_file)
        invoices.writerow(("invoice_id", "customer_id", "invoice_date", "amount", "currency"))
        payments.writerow(
            ("payment_id", "invoice_reference", "payment_date", "amount", "currency", "customer_id")
        )
        for index in range(invoice_count):
            invoice_id, customer_id = f"BENCH-I{index:07d}", f"BENCH-C{index:07d}"
            currency = ("CAD", "USD")[(index // len(PAYMENT_PATTERNS)) % 2]
            whole = 100 + index % 901
            invoices.writerow((invoice_id, customer_id, "2025-01-15", f"{whole}.00", currency))
            references = {"invoice": invoice_id, "orphan": f"UNKNOWN-{index:07d}", "missing": ""}
            for suffix, reference_mode, percent in PAYMENT_PATTERNS[index % len(PAYMENT_PATTERNS)]:
                dollars, cents = divmod(whole * percent, 100)
                payments.writerow(
                    (
                        f"BENCH-P{index:07d}-{suffix}",
                        references[reference_mode],
                        "2025-01-17",
                        f"{dollars}.{cents:02d}",
                        currency,
                        customer_id,
                    )
                )
    return invoice_path, payment_path


def benchmark(size: int, repeat: int, explain: bool) -> None:
    ingestion_times, reconciliation_times, total_times = [], [], []
    with TemporaryDirectory() as directory:
        invoice_path, payment_path = generate(Path(directory), size)
        for _ in range(repeat):
            start = perf_counter()
            invoices = read_csv(invoice_path, "invoice")
            payments = read_csv(payment_path, "payment")
            ingested = perf_counter()
            result = reconcile(invoices, payments)
            finished = perf_counter()
            ingestion_times.append(ingested - start)
            reconciliation_times.append(finished - ingested)
            total_times.append(finished - start)
    summary = {row["metric"]: row["count"] for row in result.summary.records()}
    print(
        f"{len(invoices):,} invoice rows, {len(payments):,} payment rows | "
        f"ingestion {median(ingestion_times):.3f}s | "
        f"reconciliation {median(reconciliation_times):.3f}s | "
        f"total {median(total_times):.3f}s"
    )
    print(
        f"  Invoices: {summary['fully_settled_invoices']} settled, "
        f"{summary['partially_settled_invoices']} partial, "
        f"{summary['overpaid_invoice_groups']} overpaid, {summary['unmatched_invoices']} unmatched"
    )
    print(
        f"  Payments: {summary['confirmed_payments']} confirmed, "
        f"{summary['unmatched_payments']} unmatched, {summary['unresolved_payments']} unresolved, "
        f"{summary['duplicate_records']} duplicate rows"
    )
    if explain:
        plan = explain_settlements(invoices, payments)
        encoding = sys.stdout.encoding or "utf-8"
        print(plan.encode(encoding, errors="replace").decode(encoding))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sizes", type=int, nargs="+", default=[1_000, 20_000])
    parser.add_argument("--repeat", type=int, default=3)
    parser.add_argument(
        "--explain", action="store_true", help="Profile the first size's settlement."
    )
    args = parser.parse_args()
    if min(args.sizes) < 1 or args.repeat < 1:
        parser.error("Sizes and repeat count must be positive.")
    print(
        f"Python {platform.python_version()} | DuckDB {duckdb.__version__} | "
        f"{platform.system()} {platform.release()} {platform.machine()} | "
        f"{os.cpu_count()} logical CPUs, DuckDB threads=1 | median of {args.repeat} run(s)"
    )
    for index, size in enumerate(args.sizes):
        benchmark(size, args.repeat, args.explain and index == 0)


if __name__ == "__main__":
    main()
