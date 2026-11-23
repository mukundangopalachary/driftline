"""Changelog entries through check_source, the LLM (faked), storage and review, against real Postgres."""

import json
from typing import Any, cast

import httpx
import psycopg
import pytest
import redis
import respx

from driftline_collector.check import check_source
from driftline_collector.extract import Extractor
from driftline_collector.llm import LlmError, ResponseCache
from driftline_collector.review import decide, find_group, interactive, pending_groups
from driftline_collector.sync import sync_sources

from .fakes import DictRedis, FakeLlm, change
from .helpers import SPEC_URL, registry, source

LOG_URL = "https://specs.example.test/CHANGELOG.md"
MAX = 1_000_000
SPEC = json.dumps({"openapi": "3.0.0", "paths": {"/rate_limit": {"get": {}}, "/orgs/{org}/teams": {"post": {}}}})

V1 = "# Changes\n\n## Version 2022-11-28\n\n- **First version**\n"
V2 = V1.replace(
    "## Version 2022-11-28",
    "## Version 2026-03-10\n\n"
    "- **Remove deprecated `rate` property from rate limit endpoint**\n  Use `resources.core`.\n\n"
    "- **Remove deprecated `permission` property from request when a team is created**\n\n"
    "## Version 2022-11-28",
)

SPEC_SOURCE = source("github-spec", url=SPEC_URL)
LOG_SOURCE = source("github-log", url=LOG_URL, kind="changelog_markdown", format="markdown")


@pytest.fixture
def client() -> httpx.Client:
    return httpx.Client()


@pytest.fixture
def synced(conn: psycopg.Connection) -> psycopg.Connection:
    sync_sources(conn, registry(("github", SPEC_SOURCE), ("github", LOG_SOURCE)))
    return conn


def extractor(*answers: object) -> tuple[Extractor, FakeLlm]:
    llm = FakeLlm(*answers)
    return Extractor(llm, ResponseCache(cast(redis.Redis, DictRedis()))), llm


def serve_log(*bodies: str) -> None:
    respx.get(LOG_URL).mock(side_effect=[httpx.Response(200, content=b.encode()) for b in bodies])


def rows(conn: psycopg.Connection) -> list[tuple[Any, ...]]:
    return conn.execute(
        """
        select c.change_type, c.severity, c.status, c.classifier, c.confidence::float, c.api_version,
               c.from_snapshot_id is null, c.llm_extraction_id is not null, e.http_method, e.path, c.review_note
        from api_changes c left join api_change_endpoints e on e.api_change_id = c.id
        order by e.path nulls last, c.change_type
        """
    ).fetchall()


@respx.mock
def test_new_entries_are_extracted_checked_and_stored(synced: psycopg.Connection, client: httpx.Client) -> None:
    respx.get(SPEC_URL).mock(return_value=httpx.Response(200, content=SPEC.encode()))
    check_source(synced, client, SPEC_SOURCE, MAX)
    serve_log(V1, V2)
    ex, llm = extractor(
        {"changes": [change()]},
        {
            "changes": [
                change(
                    quote="Remove deprecated `permission` property",
                    endpoints=[{"method": "POST", "path": "/orgs/{org}/teams"}, {"method": "GET", "path": "/nope"}],
                    confidence=0.97,
                )
            ]
        },
    )
    baseline = check_source(synced, client, LOG_SOURCE, MAX, ex)
    assert baseline.changes == 0 and llm.calls == []  # the first version is the baseline, nothing sent

    outcome = check_source(synced, client, LOG_SOURCE, MAX, ex)
    assert (outcome.result, outcome.changes, outcome.held) == ("changed", 3, 2)
    assert len(llm.calls) == 2 and "Section heading: Version 2026-03-10" in llm.calls[0]
    held_note = "held: endpoint not in the vendor's spec: GET /nope"
    assert rows(synced) == [
        ("breaking", "high", "pending_review", "llm", 0.97, "2026-03-10", True, True, "GET", "/nope", held_note),
        (
            "breaking",
            "high",
            "pending_review",
            "llm",
            0.97,
            "2026-03-10",
            True,
            True,
            "POST",
            "/orgs/{org}/teams",
            held_note,
        ),
        ("breaking", "high", "accepted", "llm", 0.95, "2026-03-10", True, True, "GET", "/rate_limit", None),
    ]
    assert synced.execute("select distinct models from api_changes").fetchall() == [(None,)]
    extraction = synced.execute("select count(*), bool_and(parsed_ok), sum(input_tokens) from llm_extractions")
    assert extraction.fetchone() == (2, True, 20)


@respx.mock
def test_a_failed_model_call_stores_nothing_and_the_next_check_resumes_from_the_cache(
    synced: psycopg.Connection, client: httpx.Client
) -> None:
    serve_log(V1, V2, V2)
    ex, llm = extractor({"changes": [change()]}, LlmError("429 quota"), {"changes": [change(quote="Remove")]})
    check_source(synced, client, LOG_SOURCE, MAX, ex)

    failed = check_source(synced, client, LOG_SOURCE, MAX, ex)
    assert failed.result == "failed" and failed.error == "LLM call failed: 429 quota"
    assert synced.execute("select count(*) from source_snapshots").fetchone() == (1,)

    retried = check_source(synced, client, LOG_SOURCE, MAX, ex)
    assert retried.result == "changed" and retried.changes == 2
    assert len(llm.calls) == 3  # the first entry's answer came from the cache the second time
    # One extraction row per model answer; the cached one is stored once.
    assert synced.execute("select count(*) from llm_extractions").fetchone() == (2,)


@respx.mock
def test_without_an_llm_new_entries_fail_the_check_instead_of_being_lost(
    synced: psycopg.Connection, client: httpx.Client
) -> None:
    serve_log(V1, V2)
    check_source(synced, client, LOG_SOURCE, MAX, None)
    outcome = check_source(synced, client, LOG_SOURCE, MAX, None)
    assert outcome.result == "failed" and outcome.error == "2 new entries but no LLM configured"
    assert synced.execute("select count(*) from source_snapshots").fetchone() == (1,)


@respx.mock
def test_an_answer_that_does_not_parse_becomes_a_held_placeholder(
    synced: psycopg.Connection, client: httpx.Client
) -> None:
    serve_log(V1, V2.replace("- **Remove deprecated `permission`", "- Remove deprecated `permission`"))
    ex, _ = extractor("not json at all", {"changes": [change(quote="Remove deprecated `permission`")]})
    check_source(synced, client, LOG_SOURCE, MAX, ex)
    check_source(synced, client, LOG_SOURCE, MAX, ex)
    placeholder = synced.execute(
        """
        select c.change_type, c.confidence::float, c.status, c.source_quote like '- **Remove deprecated `rate`%%',
               x.parsed_ok
        from api_changes c join llm_extractions x on x.id = c.llm_extraction_id
        where c.summary like 'Could not extract%%'
        """
    ).fetchall()
    assert placeholder == [("docs_only", 0.0, "pending_review", True, False)]


@respx.mock
def test_review_accepts_with_a_corrected_type_and_rejects(synced: psycopg.Connection, client: httpx.Client) -> None:
    serve_log(V1, V2)
    low = {"changes": [change(confidence=0.5)]}
    other = {"changes": [change(quote="Remove deprecated `permission`", endpoints=[], confidence=0.6)]}
    ex, _ = extractor(low, other)
    check_source(synced, client, LOG_SOURCE, MAX, ex)
    check_source(synced, client, LOG_SOURCE, MAX, ex)

    groups = sorted(pending_groups(synced), key=lambda g: g.confidence or 0)
    assert [(g.endpoints, g.confidence) for g in groups] == [(["GET /rate_limit"], 0.5), ([], 0.6)]

    decide(synced, find_group(synced, groups[0].ref), accept=True, note="checked the docs", change_type="deprecation")
    answers = iter(["x", "r", "not an API change"])
    said: list[str] = []
    interactive(synced, ask=lambda _: next(answers), say=said.append)

    result = synced.execute(
        "select change_type, severity, status, reviewed_at is not null, review_note from api_changes order by status"
    ).fetchall()
    assert result == [
        (
            "deprecation",
            "medium",
            "accepted",
            True,
            "held: confidence 0.50 below 0.90; reviewer: checked the docs; type corrected from breaking",
        ),
        ("breaking", "high", "rejected", True, "held: confidence 0.60 below 0.90; reviewer: not an API change"),
    ]
    assert "unknown choice" in said and pending_groups(synced) == []
    with pytest.raises(LookupError):
        find_group(synced, "ffffffff")


@respx.mock
def test_model_names_are_stored_on_the_change(synced: psycopg.Connection, client: httpx.Client) -> None:
    serve_log(V1, V2)
    shutdown = change(
        change_type="deprecation", endpoints=[], models=["models/gemini-2.0-flash", "gemini-2.0-flash", " "]
    )
    ex, _ = extractor({"changes": [shutdown]}, {"changes": [change(quote="Remove deprecated `permission`")]})
    check_source(synced, client, LOG_SOURCE, MAX, ex)
    check_source(synced, client, LOG_SOURCE, MAX, ex)
    assert synced.execute("select models from api_changes where change_type = 'deprecation'").fetchone() == (
        ["gemini-2.0-flash"],
    )
