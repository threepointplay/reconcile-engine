import json
from email.message import Message
from urllib.error import HTTPError

import pytest

from reconcile_engine import ai_provider
from reconcile_engine.ai_provider import ChatCompletionsProvider, JsonEndpoint, ProviderError, Usage


@pytest.mark.parametrize(
    "url",
    [
        "http://example.test/chat",
        "https://token@example.test/chat",
        "https://example.test/chat?key=secret",
        "file:///etc/hosts",
    ],
)
def test_endpoint_rejects_unsupported_addresses(url: str) -> None:
    with pytest.raises(ValueError, match="HTTPS endpoint or a loopback"):
        JsonEndpoint(url, "synthetic-token")


def test_endpoint_requires_remote_token_but_local_is_optional() -> None:
    with pytest.raises(ValueError, match="RECONCILE_AI_API_KEY"):
        JsonEndpoint("https://example.test/chat")
    JsonEndpoint("http://127.0.0.1:11434/v1/chat/completions")
    assert "synthetic-token" not in repr(
        JsonEndpoint("https://example.test/chat", "synthetic-token")
    )


@pytest.mark.parametrize(
    ("content", "finish", "refusal", "reason"),
    [
        ('{"ranking":[]}', "stop", None, None),
        (None, "stop", "policy text", "provider_refusal"),
        ("{", "length", None, "provider_incomplete_response"),
    ],
)
def test_chat_adapter_sends_structured_evidence_only_and_reads_usage(
    monkeypatch: pytest.MonkeyPatch,
    content: str | None,
    finish: str,
    refusal: str | None,
    reason: str | None,
) -> None:
    schema: dict[str, object] = {"type": "object"}

    def post(endpoint: JsonEndpoint, body: dict[str, object]) -> dict[str, object]:
        assert endpoint.url == "http://127.0.0.1:11434/v1/chat/completions"
        assert body["model"] == "test-model"
        messages = body["messages"]
        assert isinstance(messages, list)
        assert messages[0] == {"role": "system", "content": "review only"}
        assert json.loads(messages[1]["content"]) == {"untrusted": "field"}
        assert body["response_format"] == {
            "type": "json_schema",
            "json_schema": {"name": "exception_review", "strict": True, "schema": schema},
        }
        assert "tools" not in body
        return {
            "choices": [
                {
                    "finish_reason": finish,
                    "message": {"content": content, "refusal": refusal},
                }
            ],
            "model": "test-model-version",
            "usage": {"prompt_tokens": 42, "completion_tokens": 17},
        }

    monkeypatch.setattr(JsonEndpoint, "post", post)
    endpoint = JsonEndpoint("http://127.0.0.1:11434/v1/chat/completions")
    provider = ChatCompletionsProvider(endpoint, "test-model")
    expected = Usage(42, 17, "test-model-version")
    if reason:
        with pytest.raises(ProviderError, match=reason) as failure:
            provider.complete("review only", {"untrusted": "field"}, schema)
        assert failure.value.usage == expected
    else:
        completion = provider.complete("review only", {"untrusted": "field"}, schema)
        assert completion.output == content
        assert completion.usage == expected


@pytest.mark.parametrize(
    ("failure", "reason"),
    [
        (TimeoutError("server returned sensitive data"), "provider_unavailable"),
        (
            HTTPError("https://example.test", 429, "server response", Message(), None),
            "provider_http_429",
        ),
    ],
)
def test_transport_reports_sanitized_failures(
    monkeypatch: pytest.MonkeyPatch, failure: OSError, reason: str
) -> None:
    class Unavailable:
        def open(self, request: object, timeout: float) -> None:
            assert timeout == 2
            raise failure

    monkeypatch.setattr(ai_provider, "build_opener", lambda *_handlers: Unavailable())
    endpoint = JsonEndpoint("http://127.0.0.1:11434/v1/chat/completions", timeout=2)
    with pytest.raises(ProviderError) as exc:
        endpoint.post({"evidence": "synthetic evidence"})
    assert str(exc.value) == reason
