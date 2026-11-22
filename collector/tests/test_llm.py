from typing import Any, cast

import redis

from driftline_collector.changelog import Entry
from driftline_collector.extract import ExtractedChange, Extractor, hold_reasons
from driftline_collector.llm import CACHE_TTL, ResponseCache, cache_key

from .fakes import DictRedis, FakeLlm, change

ENTRY = Entry("Version 2026-03-10", "- **Remove deprecated `rate` property from rate limit endpoint**\n  More text.")


def cache(store: DictRedis) -> ResponseCache:
    return ResponseCache(cast(redis.Redis, store))


def test_cache_key_covers_model_prompt_settings_and_input_but_not_line_endings() -> None:
    base = cache_key("m", "p1", {"t": 0}, "a\nb")
    assert base.startswith("llm:v1:")
    assert cache_key("m", "p1", {"t": 0}, "a  \r\nb\n") == base
    assert (
        len(
            {
                base,
                cache_key("m2", "p1", {"t": 0}, "a\nb"),
                cache_key("m", "p2", {"t": 0}, "a\nb"),
                cache_key("m", "p1", {"t": 1}, "a\nb"),
                cache_key("m", "p1", {"t": 0}, "a\nc"),
            }
        )
        == 5
    )


def test_a_usable_answer_is_cached_with_a_ttl_and_reused() -> None:
    store, llm = DictRedis(), FakeLlm({"changes": [change()]})
    extractor = Extractor(llm, cache(store))
    first = extractor.extract("github", ENTRY)
    second = extractor.extract("github", ENTRY)
    assert len(llm.calls) == 1 and second.call.cached and not first.call.cached
    assert first.changes == second.changes and first.problem is None
    assert list(store.ttl.values()) == [int(CACHE_TTL.total_seconds())]


def test_an_unusable_answer_is_not_cached() -> None:
    store = DictRedis()
    result = Extractor(FakeLlm("not json", {"changes": []}), cache(store)).extract("github", ENTRY)
    assert result.problem is not None and result.changes == []
    assert store.data == {}


def test_the_cache_fails_open() -> None:
    llm = FakeLlm({"changes": [change()]})
    result = Extractor(llm, cache(DictRedis(broken=True))).extract("github", ENTRY)
    assert result.problem is None and len(llm.calls) == 1


def parsed(**overrides: Any) -> ExtractedChange:
    return ExtractedChange.model_validate(change(**overrides))


def test_thresholds_and_checks() -> None:
    spec = {("GET", "/rate_limit"), ("POST", "/orgs/{}/teams")}
    assert hold_reasons(parsed(confidence=0.90), ENTRY, spec) == []
    assert hold_reasons(parsed(confidence=0.89), ENTRY, spec) == ["confidence 0.89 below 0.90"]
    assert hold_reasons(parsed(change_type="deprecation", confidence=0.80), ENTRY, spec) == []
    assert hold_reasons(parsed(quote="Remove the rate property"), ENTRY, spec) == [
        "quote not found word for word in the entry"
    ]
    # Bold markers and line wrapping do not count against the quote.
    assert hold_reasons(parsed(quote="**Remove deprecated `rate`  property**"), ENTRY, spec) == []
    assert hold_reasons(parsed(endpoints=[{"method": "GET", "path": "/rate"}]), ENTRY, spec) == [
        "endpoint not in the vendor's spec: GET /rate"
    ]
    # Path parameter names do not have to match the spec's.
    assert hold_reasons(parsed(endpoints=[{"method": "POST", "path": "/orgs/{owner}/teams"}]), ENTRY, spec) == []
    # Without a spec for the vendor, the endpoint check is skipped.
    assert hold_reasons(parsed(endpoints=[{"method": "GET", "path": "/rate"}]), ENTRY, None) == []
