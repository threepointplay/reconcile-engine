"""Minimal transport for structured review providers."""

import http.client
import json
import math
import os
from dataclasses import dataclass, field
from threading import Lock
from typing import Protocol
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

# Desktop settings can change between requests. Keep a key paired with its own endpoint.
configuration_lock = Lock()


@dataclass(frozen=True, slots=True)
class Usage:
    input_tokens: int | None = None
    output_tokens: int | None = None
    served_model: str | None = None


class ProviderError(Exception):
    """A sanitized failure suitable for the review report."""

    def __init__(self, reason: str, usage: Usage | None = None) -> None:
        super().__init__(reason)
        self.usage = usage


@dataclass(frozen=True, slots=True)
class Completion:
    output: str
    usage: Usage = Usage()


class ReviewProvider(Protocol):
    """Return structured completions and translate expected failures to ProviderError."""

    @property
    def model(self) -> str: ...

    def complete(
        self, instructions: str, evidence: dict[str, object], schema: dict[str, object]
    ) -> Completion: ...


class _NoRedirect(HTTPRedirectHandler):
    def redirect_request(
        self, req: Request, fp: object, code: int, msg: str, headers: object, newurl: str
    ) -> None:
        return None


@dataclass(frozen=True, slots=True)
class JsonEndpoint:
    url: str
    api_key: str = field(default="", repr=False)
    timeout: float = 15

    def __post_init__(self) -> None:
        url = urlsplit(self.url)
        local = url.hostname in {"localhost", "127.0.0.1", "::1"}
        if (
            not url.hostname
            or not (url.scheme == "https" or (local and url.scheme == "http"))
            or url.username is not None
            or url.query
            or url.fragment
            or any(char.isspace() or ord(char) < 32 for char in self.url)
        ):
            raise ValueError("Use an HTTPS endpoint or a loopback HTTP endpoint.")
        if not local and not self.api_key:
            raise ValueError("Set RECONCILE_AI_API_KEY for a remote endpoint.")
        if not math.isfinite(self.timeout) or not 0 < self.timeout <= 120:
            raise ValueError("The AI timeout must be between 0 and 120 seconds.")
        if any(not 32 < ord(char) < 127 for char in self.api_key):
            raise ValueError("The AI key must be a single printable token.")

    def post(self, payload: dict[str, object]) -> dict[str, object]:
        # Identify the application explicitly. Groq's edge rejects urllib's default user agent.
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json",
            "User-Agent": "ReconcileEngine/4.1.1",
        }
        if self.api_key:
            headers["Authorization"] = f"Bearer {self.api_key}"
        request = Request(self.url, data=json.dumps(payload).encode(), headers=headers)
        opener = build_opener(ProxyHandler({}), _NoRedirect())
        try:
            with opener.open(request, timeout=self.timeout) as response:
                body = response.read(2_000_001)
        except HTTPError as exc:
            exc.close()
            raise ProviderError(f"provider_http_{exc.code}") from None
        except (OSError, http.client.HTTPException, ValueError):
            raise ProviderError("provider_unavailable") from None
        if len(body) > 2_000_000:
            raise ProviderError("provider_response_too_large")
        try:
            result = json.loads(body)
        except (ValueError, RecursionError):
            raise ProviderError("provider_invalid_response") from None
        if not isinstance(result, dict):
            raise ProviderError("provider_invalid_response")
        return result


@dataclass(frozen=True, slots=True)
class ChatCompletionsProvider:
    endpoint: JsonEndpoint
    model: str

    @classmethod
    def from_env(cls) -> "ChatCompletionsProvider":
        with configuration_lock:
            model = os.environ.get("RECONCILE_AI_MODEL", "").strip()
            url = os.environ.get("RECONCILE_AI_ENDPOINT", "").strip()
            key = os.environ.get("RECONCILE_AI_API_KEY", "")
        if not model or not url:
            raise ValueError("Set RECONCILE_AI_MODEL and RECONCILE_AI_ENDPOINT.")
        try:
            timeout = float(os.environ.get("RECONCILE_AI_TIMEOUT", "15"))
        except ValueError:
            raise ValueError("The AI timeout must be numeric.") from None
        return cls(JsonEndpoint(url, key, timeout), model)

    def complete(
        self, instructions: str, evidence: dict[str, object], schema: dict[str, object]
    ) -> Completion:
        result = self.endpoint.post(
            {
                "model": self.model,
                "messages": [
                    {"role": "system", "content": instructions},
                    {"role": "user", "content": json.dumps(evidence, ensure_ascii=False)},
                ],
                "response_format": {
                    "type": "json_schema",
                    "json_schema": {"name": "exception_review", "strict": True, "schema": schema},
                },
                "max_completion_tokens": 700,
                "temperature": 0,
            }
        )
        counts = result.get("usage")
        if not isinstance(counts, dict):
            counts = {}
        model = result.get("model")
        usage = Usage(
            _token_count(counts.get("prompt_tokens")),
            _token_count(counts.get("completion_tokens")),
            model if isinstance(model, str) and len(model) <= 128 else None,
        )
        choices = result.get("choices")
        if not isinstance(choices, list) or len(choices) != 1 or not isinstance(choices[0], dict):
            raise ProviderError("provider_invalid_response", usage)
        choice = choices[0]
        message = choice.get("message")
        if not isinstance(message, dict):
            raise ProviderError("provider_invalid_response", usage)
        if message.get("refusal"):
            raise ProviderError("provider_refusal", usage)
        content = message.get("content")
        if choice.get("finish_reason") != "stop" or not isinstance(content, str):
            raise ProviderError("provider_incomplete_response", usage)
        return Completion(content, usage)


def _token_count(value: object) -> int | None:
    return value if isinstance(value, int) and not isinstance(value, bool) and value >= 0 else None
