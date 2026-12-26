"""Measure import and matching through the local V4 API with disposable synthetic workspaces."""

import argparse
import json
import statistics
import time
from typing import Any
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
from uuid import uuid4


def sample(scale: int) -> tuple[str, str]:
    invoices = ["invoice_id,customer_id,invoice_date,amount,currency"]
    payments = ["payment_id,customer_id,payment_date,amount,currency,invoice_reference"]
    for case in range(scale):
        customer = f"B{case}"
        inv = f"I{case}"
        base = f"{customer},2026-01-03"
        invoices.append(f"{inv},{customer},2026-01-01,100.00,CAD")
        match case % 5:
            case 0:
                payments.append(f"P{case},{base},60.00,CAD,{inv}")
            case 1:
                payments.append(f"P{case},{base},120.00,CAD,{inv}")
            case 2:
                invoices.append(f"{inv}B,{customer},2026-01-02,30.00,CAD")
                payments.append(f"P{case},{base},130.00,CAD,{inv};{inv}B")
            case 3:
                payments.append(f"P{case}A,{base},30.00,CAD,")
                payments.append(f"P{case}B,{base},70.00,CAD,")
            case _:
                invoices.append(f"{inv}B,{customer},2026-01-02,100.00,CAD")
                payments.append(f"P{case},{base},100.00,CAD,")
    for record in range(12):
        invoices.append(f"LIMIT-I{record},LIMIT,2026-01-01,20.00,CAD")
        payments.append(f"LIMIT-P{record},LIMIT,2026-01-02,20.00,CAD,")
    return "\n".join(invoices) + "\n", "\n".join(payments) + "\n"


def send(url: str, data: bytes, headers: dict[str, str]) -> dict[str, Any]:
    with urlopen(Request(url, data=data, headers=headers), timeout=60) as response:
        result = json.load(response)
    if not isinstance(result, dict):
        raise ValueError("Unexpected response from workspace API")
    return result


def submit(url: str, data: dict[str, object]) -> dict[str, Any]:
    return send(url, json.dumps(data).encode(), {"Content-Type": "application/json"})


def upload(url: str, kind: str, content: str) -> None:
    boundary = uuid4().hex
    mime = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="kind"\r\n\r\n{kind}\r\n'
        f'--{boundary}\r\nContent-Disposition: form-data; name="namespace"\r\n\r\nbench\r\n'
        f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{kind}.csv"\r\n'
        f"Content-Type: text/csv\r\n\r\n{content}\r\n--{boundary}--\r\n"
    )
    result = send(
        url,
        mime.encode(),
        {
            "Content-Type": f"multipart/form-data; boundary={boundary}",
            "Idempotency-Key": str(uuid4()),
        },
    )["result"]
    if not result["valid"] or result["accepted"] != content.count("\n") - 1:
        raise ValueError(f"Benchmark import failed for {kind}")


def trial(base: str, scale: int, index: int) -> tuple[float, float, dict[str, Any]]:
    invoices, payments = sample(scale)
    workspace = f"{base}/{submit(base, {'requestId': str(uuid4()), 'name': f'Benchmark {scale} · {index}'})['id']}"
    started = time.perf_counter()
    upload(workspace + "/imports", "invoice", invoices)
    upload(workspace + "/imports", "payment", payments)
    imported = time.perf_counter()
    report = submit(
        workspace + "/runs", {"requestId": str(uuid4()), "windowDays": 30, "autoReferences": True}
    )["snapshot"]
    evaluated = time.perf_counter()
    if report["recordLimitReached"] or not all(row["valid"] for row in report["controls"]):
        raise ValueError("Benchmark run exceeded record or control bounds")
    return imported - started, evaluated - imported, report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", default="http://127.0.0.1:8080")
    parser.add_argument("--sizes", nargs="+", type=int, default=[100, 500, 2000])
    parser.add_argument("--repetitions", type=int, default=3)
    args = parser.parse_args()
    parts = urlsplit(args.origin)
    if parts.scheme != "http" or parts.hostname not in {"localhost", "127.0.0.1", "::1"}:
        parser.error("Use a loopback HTTP origin")
    if not 1 <= args.repetitions <= 20 or any(not 1 <= size <= 5500 for size in args.sizes):
        parser.error("Use 1–20 repetitions and sizes between 1 and 5500")
    base = args.origin.rstrip("/") + "/api/v4/workspaces"
    trial(base, min(args.sizes), 0)
    print(
        "cases,records,import_p50_s,import_min_s,import_max_s,match_p50_s,match_min_s,match_max_s,groups,edges,exceptions"
    )
    for scale in args.sizes:
        trials = [trial(base, scale, index + 1) for index in range(args.repetitions)]
        imports = [result[0] for result in trials]
        matches = [result[1] for result in trials]
        stats = trials[-1][2]
        timings = [
            f"{metric(series):.4f}"
            for series in (imports, matches)
            for metric in (statistics.median, min, max)
        ]
        print(
            ",".join(
                map(
                    str,
                    [
                        scale,
                        stats["evaluatedRecords"],
                        *timings,
                        stats["automaticGroups"],
                        stats["automaticAllocations"],
                        stats["exceptions"],
                    ],
                )
            )
        )


if __name__ == "__main__":
    main()
