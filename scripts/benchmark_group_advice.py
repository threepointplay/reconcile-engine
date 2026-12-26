"""Score V4 proposal ranking on labelled synthetic cases independent of prompt examples."""

import argparse
import json
import statistics
from pathlib import Path

from reconcile_engine.ai_provider import ChatCompletionsProvider
from reconcile_engine.group_advice import Advice, Candidate, MockProvider, recommend


def score(name: str, rows: list[tuple[str | None, Advice]]) -> dict[str, object]:
    relevant = sum(expected is not None for expected, _ in rows)
    predicted = sum(bool(result.ranked) for _, result in rows)
    correct = sum(bool(result.ranked) and result.ranked[0] == expected for expected, result in rows)
    negatives = len(rows) - relevant
    true_abstentions = sum(expected is None and not result.ranked for expected, result in rows)
    times = [result.latency_ms for _, result in rows if result.latency_ms is not None]
    return {
        "method": name,
        "cases": len(rows),
        "recommendations": predicted,
        "correct": correct,
        "incorrect": predicted - correct,
        "precision": correct / predicted if predicted else None,
        "recall": correct / relevant if relevant else None,
        "incorrect_rate": (predicted - correct) / len(rows),
        "abstentions": sum(result.status == "abstained" for _, result in rows),
        "negative_cases_without_recommendation": true_abstentions / negatives
        if negatives
        else None,
        "provider_failures": sum(result.status == "unavailable" for _, result in rows),
        "successful_live_responses": sum(
            result.mode == "live" and result.status in {"recommended", "abstained"}
            for _, result in rows
        ),
        "median_latency_ms": statistics.median(times) if times else None,
        "input_tokens": sum(result.usage.input_tokens or 0 for _, result in rows)
        if any(result.usage.input_tokens is not None for _, result in rows)
        else None,
        "output_tokens": sum(result.usage.output_tokens or 0 for _, result in rows)
        if any(result.usage.output_tokens is not None for _, result in rows)
        else None,
    }


def baseline(candidates: tuple[Candidate, ...], first: bool) -> Advice:
    if candidates and (first or len(candidates) == 1):
        return Advice("baseline", "recommended", ranked=(candidates[0].alias,))
    return Advice("baseline", "abstained")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, default=Path("examples/evaluation/v4-advisory.json"))
    parser.add_argument(
        "--live",
        action="store_true",
        help="Send the synthetic candidate features to the configured provider",
    )
    args = parser.parse_args()
    corpus = json.loads(args.corpus.read_text(encoding="utf-8"))
    mock = MockProvider()
    live = ChatCompletionsProvider.from_env() if args.live else None
    results: dict[str, list[tuple[str | None, Advice]]] = {
        "first_candidate": [],
        "unique_candidate": [],
        "mock": [],
    }
    if live is not None:
        results["live"] = []
    for row in corpus:
        candidates = tuple(Candidate(*fields) for fields in row["candidates"])
        expected = row["expected"]
        results["first_candidate"].append((expected, baseline(candidates, True)))
        results["unique_candidate"].append((expected, baseline(candidates, False)))
        abstain = Advice("offline", "abstained", "no_eligible_proposals")
        results["mock"].append(
            (expected, recommend(candidates, "mock", mock) if candidates else abstain)
        )
        if live is not None:
            results["live"].append(
                (expected, recommend(candidates, "live", live) if candidates else abstain)
            )
    print(json.dumps([score(name, trials) for name, trials in results.items()], indent=2))


if __name__ == "__main__":
    main()
