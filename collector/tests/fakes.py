import json
from typing import Any

import redis

from driftline_collector.llm import LlmError, LlmResponse


class FakeLlm:
    """Answers from a queue. An exception in the queue is raised instead."""

    def __init__(self, *answers: object, model_id: str = "fake-model") -> None:
        self.answers = list(answers)
        self.model_id = model_id
        self.settings: dict[str, Any] = {"response_mime_type": "application/json"}
        self.calls: list[str] = []

    def generate_json(self, system: str, prompt: str, schema: dict[str, Any]) -> LlmResponse:
        self.calls.append(prompt)
        answer = self.answers.pop(0)
        if isinstance(answer, Exception):
            raise answer
        text = answer if isinstance(answer, str) else json.dumps(answer)
        return LlmResponse(text=text, input_tokens=10, output_tokens=20, latency_ms=5)


class DictRedis:
    """Enough of redis.Redis for the cache, with the TTL kept so tests can check it."""

    def __init__(self, broken: bool = False) -> None:
        self.data: dict[str, str] = {}
        self.ttl: dict[str, int] = {}
        self.broken = broken

    def get(self, key: str) -> str | None:
        if self.broken:
            raise redis.ConnectionError("down")
        return self.data.get(key)

    def set(self, key: str, value: str, ex: Any = None) -> None:
        if self.broken:
            raise redis.ConnectionError("down")
        self.data[key] = value
        self.ttl[key] = int(ex.total_seconds()) if ex is not None else -1


def change(
    change_type: str = "breaking",
    quote: str = "Remove deprecated `rate` property from rate limit endpoint",
    endpoints: list[dict[str, Any]] | None = None,
    confidence: float = 0.95,
    **extra: Any,
) -> dict[str, Any]:
    return {
        "change_type": change_type,
        "summary": "The rate property was removed.",
        "quote": quote,
        "endpoints": endpoints if endpoints is not None else [{"method": "GET", "path": "/rate_limit"}],
        "field": "rate",
        "effective_date": None,
        "api_version": "2026-03-10",
        "confidence": confidence,
        **extra,
    }


__all__ = ["DictRedis", "FakeLlm", "LlmError", "change"]
