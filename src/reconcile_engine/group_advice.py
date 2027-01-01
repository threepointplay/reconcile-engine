"""Optional ranking of case-local, deterministically validated allocation alternatives."""

import json
import os
import re
from dataclasses import dataclass, replace
from time import perf_counter

from .ai_provider import ChatCompletionsProvider, Completion, ProviderError, ReviewProvider, Usage

_EVIDENCE = {"REFERENCE", "EXACT", "GROUP", "PARTIAL"}
_ABSTENTION = {"competing_candidates", "insufficient_evidence"}
_INSTRUCTIONS = (
    "Rank only supplied allocation aliases justified by their deterministic evidence. "
    "An explicit reference is stronger than exact amount, which is stronger than group or "
    "partial amount compatibility. Ask the operator to verify remittance by abstaining when "
    "the leading candidates are indistinguishable or when only group or partial amount "
    "compatibility is available. Return aliases and their supplied evidence codes verbatim. "
    "Use an empty ranking and an abstention reason when you cannot recommend an association."
)


@dataclass(frozen=True, slots=True)
class Candidate:
    alias: str
    evidence: str
    edges: int
    maximum_lag: int

    def document(self) -> dict[str, str | int]:
        return {
            "alias": self.alias,
            "evidence": self.evidence,
            "edges": self.edges,
            "maximumLagDays": self.maximum_lag,
        }


@dataclass(frozen=True, slots=True)
class Advice:
    mode: str
    status: str
    reason: str | None = None
    ranked: tuple[str, ...] = ()
    model: str | None = None
    latency_ms: int | None = None
    usage: Usage = Usage()

    def document(self) -> dict[str, object]:
        return {
            "mode": self.mode,
            "status": self.status,
            "reason": self.reason,
            "ranked": self.ranked,
            "model": self.model,
            "latencyMs": self.latency_ms,
            "inputTokens": self.usage.input_tokens,
            "outputTokens": self.usage.output_tokens,
        }


def candidate_request(document: object) -> tuple[Candidate, ...]:
    if not isinstance(document, dict) or set(document) != {"candidates"}:
        raise ValueError("invalid advice request")
    values = document["candidates"]
    if not isinstance(values, list) or not 1 <= len(values) <= 8:
        raise ValueError("invalid candidate count")
    candidates = []
    seen = set()
    for row in values:
        if not isinstance(row, dict) or set(row) != {
            "alias",
            "evidence",
            "edges",
            "maximumLagDays",
        }:
            raise ValueError("invalid candidate")
        alias, evidence, edges, lag = (
            row[k] for k in ("alias", "evidence", "edges", "maximumLagDays")
        )
        if (
            not isinstance(alias, str)
            or not re.fullmatch(r"P[1-8]", alias)
            or alias in seen
            or not isinstance(evidence, str)
            or evidence not in _EVIDENCE
            or type(edges) is not int
            or not 1 <= edges <= 8
            or type(lag) is not int
            or not 0 <= lag <= 365
        ):
            raise ValueError("invalid candidate evidence")
        candidates.append(Candidate(alias, evidence, edges, lag))
        seen.add(alias)
    return tuple(candidates)


class MockProvider:
    model = "offline-rules-v1"

    def complete(
        self, instructions: str, evidence: dict[str, object], schema: dict[str, object]
    ) -> Completion:
        candidates = candidate_request(evidence)
        for strength in ("REFERENCE", "EXACT"):
            strongest = [candidate for candidate in candidates if candidate.evidence == strength]
            if len(strongest) == 1:
                candidate = strongest[0]
                return Completion(
                    json.dumps(
                        {
                            "ranked": [{"alias": candidate.alias, "evidence": candidate.evidence}],
                            "abstainReason": None,
                        }
                    )
                )
            if strongest:
                return Completion('{"ranked":[],"abstainReason":"competing_candidates"}')
        return Completion('{"ranked":[],"abstainReason":"insufficient_evidence"}')


def _validate(
    content: str, candidates: tuple[Candidate, ...]
) -> tuple[tuple[str, ...], str | None]:
    def require_unique(pairs: list[tuple[str, object]]) -> dict[str, object]:
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError("duplicate object key")
        return result

    value = json.loads(content, object_pairs_hook=require_unique)
    if not isinstance(value, dict) or set(value) != {"ranked", "abstainReason"}:
        raise ValueError("invalid response")
    ranked, reason = value["ranked"], value["abstainReason"]
    if not isinstance(ranked, list) or len(ranked) > min(3, len(candidates)):
        raise ValueError("invalid ranking")
    if not ranked:
        if not isinstance(reason, str) or reason not in _ABSTENTION:
            raise ValueError("invalid abstention")
        return (), reason
    if reason is not None:
        raise ValueError("ranking with abstention")
    known = {item.alias: item.evidence for item in candidates}
    aliases: list[str] = []
    for row in ranked:
        if not isinstance(row, dict) or set(row) != {"alias", "evidence"}:
            raise ValueError("invalid rank")
        alias = row["alias"]
        if (
            not isinstance(alias, str)
            or alias not in known
            or alias in aliases
            or row["evidence"] != known[alias]
        ):
            raise ValueError("unsupported recommendation")
        aliases.append(alias)
    return tuple(aliases), None


def recommend(candidates: tuple[Candidate, ...], mode: str, provider: ReviewProvider) -> Advice:
    schema: dict[str, object] = {
        "type": "object",
        "additionalProperties": False,
        "required": ["ranked", "abstainReason"],
        "properties": {
            "ranked": {
                "type": "array",
                "items": {
                    "type": "object",
                    "additionalProperties": False,
                    "required": ["alias", "evidence"],
                    "properties": {
                        "alias": {
                            "type": "string",
                            "enum": [candidate.alias for candidate in candidates],
                        },
                        "evidence": {"type": "string", "enum": sorted(_EVIDENCE)},
                    },
                },
            },
            "abstainReason": {"type": ["string", "null"], "enum": [*sorted(_ABSTENTION), None]},
        },
    }
    started = perf_counter()
    usage = Usage()
    try:
        completion = provider.complete(
            _INSTRUCTIONS,
            {"candidates": [candidate.document() for candidate in candidates]},
            schema,
        )
        usage = completion.usage
        ranking, reason = _validate(completion.output, candidates)
        return Advice(
            mode,
            "recommended" if ranking else "abstained",
            reason,
            ranking,
            usage.served_model or provider.model,
            round((perf_counter() - started) * 1000),
            usage,
        )
    except (TypeError, ValueError, RecursionError, ProviderError) as error:
        if isinstance(error, ProviderError) and error.usage:
            usage = error.usage
        return Advice(
            mode,
            "unavailable",
            "provider_error" if isinstance(error, ProviderError) else "invalid_output",
            model=usage.served_model or provider.model,
            latency_ms=round((perf_counter() - started) * 1000),
            usage=usage,
        )


def advice_mode() -> str:
    mode = os.environ.get("RECONCILE_V4_AI_MODE", "off").strip().lower()
    return mode if mode in ("mock", "live") else "off"


def advise(document: object, expected_mode: str | None = None) -> dict[str, object]:
    candidates = candidate_request(document)
    mode = advice_mode()
    if expected_mode and mode != expected_mode:
        return Advice("off", "unavailable", "settings_changed").document()
    if mode == "mock":
        return recommend(candidates, mode, MockProvider()).document()
    if mode == "live":
        try:
            provider = ChatCompletionsProvider.from_env()
            provider = replace(
                provider,
                endpoint=replace(provider.endpoint, timeout=min(17, provider.endpoint.timeout)),
            )
        except ValueError:
            return Advice(mode, "unavailable", "provider_not_configured").document()
        return recommend(candidates, mode, provider).document()
    return Advice("off", "disabled").document()
