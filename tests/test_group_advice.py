import json
from dataclasses import dataclass

import pytest

from reconcile_engine.ai_provider import Completion, ProviderError, Usage
from reconcile_engine.group_advice import (
    Candidate,
    MockProvider,
    advise,
    candidate_request,
    recommend,
)


def test_offline_choice_cannot_turn_into_external_request(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("RECONCILE_V4_AI_MODE", "live")
    document = {"candidates": [Candidate("P1", "EXACT", 1, 2).document()]}
    result = advise(document, expected_mode="mock")
    assert result["status"] == "unavailable"
    assert result["reason"] == "settings_changed"


@dataclass
class Provider:
    result: str | ProviderError
    model: str = "fixture"

    def complete(
        self, instructions: str, evidence: dict[str, object], schema: dict[str, object]
    ) -> Completion:
        if isinstance(self.result, ProviderError):
            raise self.result
        return Completion(self.result, Usage(23, 7, "served-fixture"))


@pytest.mark.parametrize(
    ("candidates", "status", "ranked"),
    [
        (
            (Candidate("P1", "REFERENCE", 2, 11), Candidate("P2", "EXACT", 1, 1)),
            "recommended",
            ("P1",),
        ),
        ((Candidate("P1", "EXACT", 1, 2), Candidate("P2", "EXACT", 1, 3)), "abstained", ()),
        ((Candidate("P1", "GROUP", 3, 12), Candidate("P2", "GROUP", 4, 12)), "abstained", ()),
        ((Candidate("P1", "PARTIAL", 1, 2),), "abstained", ()),
    ],
)
def test_mock_ranks_strong_evidence_and_abstains_on_ambiguity(
    candidates: tuple[Candidate, ...], status: str, ranked: tuple[str, ...]
) -> None:
    result = recommend(candidates, "mock", MockProvider())
    assert (result.status, result.ranked, result.mode) == (status, ranked, "mock")
    assert result.usage.input_tokens is None


@pytest.mark.parametrize(
    "output",
    [
        '{"ranked":[{"alias":"P2","evidence":"EXACT"}],"abstainReason":null}',
        '{"ranked":[{"alias":"P1","evidence":"REFERENCE"}],"abstainReason":null}',
        '{"ranked":[],"abstainReason":null}',
        '{"ranked":[],"ranked":[],"abstainReason":"insufficient_evidence"}',
        '{"ranked":[{"alias":"P1","evidence":"EXACT","amount":100}],"abstainReason":null}',
    ],
)
def test_invalid_output_is_ignored_with_provider_metrics(output: str) -> None:
    result = recommend((Candidate("P1", "EXACT", 1, 2),), "live", Provider(output))
    assert (result.status, result.reason, result.ranked) == ("unavailable", "invalid_output", ())
    assert result.usage == Usage(23, 7, "served-fixture")


def test_keeps_provider_failure_and_explicit_opt_in_separate(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    document = {"candidates": [Candidate("P1", "EXACT", 1, 2).document()]}
    monkeypatch.delenv("RECONCILE_V4_AI_MODE", raising=False)
    assert advise(document)["status"] == "disabled"
    monkeypatch.setenv("RECONCILE_V4_AI_MODE", "live")
    monkeypatch.delenv("RECONCILE_AI_ENDPOINT", raising=False)
    assert advise(document)["reason"] == "provider_not_configured"
    failures = recommend(candidate_request(document), "live", Provider(ProviderError("timeout")))
    assert failures.reason == "provider_error"
    monkeypatch.setenv("RECONCILE_V4_AI_MODE", "mock")
    result = advise(document)
    assert json.loads(json.dumps(result))["ranked"] == ["P1"]


def test_advisory_request_rejects_unstructured_source_data() -> None:
    evidence = {"alias": "P1", "evidence": "EXACT", "edges": 1, "maximumLagDays": 2}
    with pytest.raises(ValueError, match="invalid candidate"):
        candidate_request({"candidates": [dict(evidence, source_id="raw-reference")]})
    with pytest.raises(ValueError, match="invalid candidate evidence"):
        candidate_request({"candidates": [dict(evidence, edges=True)]})
