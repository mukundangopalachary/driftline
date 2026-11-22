"""The thin LLM wrapper and its Redis response cache (docs/decisions/0021).

The rest of the collector only sees `LlmClient`, so the provider and model are swappable by config. Today the
one implementation is Gemini, through Google's official SDK.

Cache rules from 0021: key `llm:v1:<sha256>` over model id, prompt version, settings and normalised input;
7-day lifetime, always set (Redis must keep the API's blacklist keys, so nothing here may live forever); and the
cache fails open: if Redis is down, the model is called and the run goes on.
"""

import hashlib
import json
import logging
import time
from dataclasses import dataclass
from datetime import timedelta
from typing import Any, Protocol

import redis

log = logging.getLogger(__name__)

CACHE_TTL = timedelta(days=7)
CACHE_PREFIX = "llm:v1:"


@dataclass(frozen=True)
class LlmResponse:
    text: str
    input_tokens: int | None
    output_tokens: int | None
    latency_ms: int


class LlmError(Exception):
    """The call itself failed (network, quota, server). Retrying later may work."""


class LlmClient(Protocol):
    model_id: str
    settings: dict[str, Any]

    def generate_json(self, system: str, prompt: str, schema: dict[str, Any]) -> LlmResponse: ...


class GeminiClient:
    def __init__(
        self,
        api_key: str,
        model_id: str,
        thinking_level: str | None,
        timeout_seconds: int = 90,
        min_interval_seconds: float = 0.0,
    ) -> None:
        from google import genai
        from google.genai import types

        # Bounded time and retries: a busy model fails the check quickly, and the next check tries again.
        options = types.HttpOptions(
            api_version="v1beta",  # the SDK default; v1 rejects system instructions
            timeout=timeout_seconds * 1000,
            retry_options=types.HttpRetryOptions(attempts=2),
        )
        self._client = genai.Client(api_key=api_key, http_options=options)
        self.model_id = model_id
        # Free tier allows few requests per minute (5 for gemini-2.5-flash, seen in a 429 on 2026-11-22), so calls
        # are spaced out instead of bursting into the limit.
        self._min_interval = min_interval_seconds
        self._last_call = 0.0
        self.settings: dict[str, Any] = {"response_mime_type": "application/json", "thinking_level": thinking_level}

    def generate_json(self, system: str, prompt: str, schema: dict[str, Any]) -> LlmResponse:
        from google.genai import errors, types

        config = types.GenerateContentConfig(
            system_instruction=system,
            response_mime_type="application/json",
            response_json_schema=schema,
            thinking_config=types.ThinkingConfig(thinking_level=self.settings["thinking_level"])
            if self.settings["thinking_level"]
            else None,
        )
        wait = self._last_call + self._min_interval - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        started = self._last_call = time.monotonic()
        try:
            response = self._client.models.generate_content(model=self.model_id, contents=prompt, config=config)
        except (errors.APIError, OSError) as exc:
            raise LlmError(f"{type(exc).__name__}: {exc}"[:500]) from exc
        usage = response.usage_metadata
        return LlmResponse(
            text=response.text or "",
            input_tokens=usage.prompt_token_count if usage else None,
            output_tokens=usage.candidates_token_count if usage else None,
            latency_ms=int((time.monotonic() - started) * 1000),
        )


def cache_key(model_id: str, prompt_version: str, settings: dict[str, Any], text: str) -> str:
    normalised = "\n".join(line.rstrip() for line in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"))
    material = json.dumps(
        {"model": model_id, "prompt": prompt_version, "settings": settings, "input": normalised.strip()},
        sort_keys=True,
        ensure_ascii=False,
    )
    return CACHE_PREFIX + hashlib.sha256(material.encode()).hexdigest()


class ResponseCache:
    """Wraps a Redis client. Every failure is logged and treated as a miss (fail open)."""

    def __init__(self, client: redis.Redis | None) -> None:
        self._redis = client

    def get(self, key: str) -> dict[str, Any] | None:
        if self._redis is None:
            return None
        try:
            raw = self._redis.get(key)
        except redis.RedisError as exc:
            log.warning("LLM cache unavailable, calling the model: %s", exc)
            return None
        if raw is None:
            return None
        try:
            value = json.loads(raw)
        except ValueError, TypeError:
            return None
        return value if isinstance(value, dict) else None

    def put(self, key: str, value: dict[str, Any]) -> None:
        if self._redis is None:
            return
        try:
            self._redis.set(key, json.dumps(value, ensure_ascii=False), ex=CACHE_TTL)
        except redis.RedisError as exc:
            log.warning("LLM cache unavailable, answer not cached: %s", exc)
