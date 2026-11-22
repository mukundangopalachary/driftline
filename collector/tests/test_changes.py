"""Spec diffs stored through check_source, against real Postgres as the collector role."""

import json
from typing import Any

import httpx
import psycopg
import pytest
import respx

from driftline_collector import check
from driftline_collector.changes import QUOTE_LIMIT, cut_quote
from driftline_collector.check import check_source
from driftline_collector.sync import sync_sources

from .helpers import SPEC_URL, registry, source

MAX = 1_000_000


def spec_bytes(fields: dict[str, Any], extra_paths: dict[str, Any] | None = None) -> bytes:
    response = {
        "200": {
            "description": "ok",
            "content": {"application/json": {"schema": {"type": "object", "properties": fields}}},
        }
    }
    paths: dict[str, Any] = {"/v1/customers/{customer}": {"get": {"responses": response}}, **(extra_paths or {})}
    return json.dumps({"openapi": "3.0.0", "paths": paths}).encode()


V1 = spec_bytes({"id": {"type": "string"}, "rate": {"type": "integer"}})
V2 = spec_bytes({"id": {"type": "string"}}, {"/v1/charges": {"post": {"responses": {"200": {"description": "ok"}}}}})


@pytest.fixture
def client() -> httpx.Client:
    return httpx.Client()


@pytest.fixture
def synced(conn: psycopg.Connection) -> psycopg.Connection:
    sync_sources(conn, registry(("stripe", source(api_version="2026-11-18"))))
    return conn


def serve(*bodies: bytes) -> None:
    respx.get(SPEC_URL).mock(side_effect=[httpx.Response(200, content=b) for b in bodies])


def stored(conn: psycopg.Connection) -> list[tuple[Any, ...]]:
    return conn.execute(
        """
        select c.change_type, c.severity, c.summary, c.classifier, c.status, c.api_version, c.source_url,
               c.source_quote, e.http_method, e.path, e.field, c.from_snapshot_id is not null
        from api_changes c join api_change_endpoints e on e.api_change_id = c.id
        order by c.change_type, c.summary
        """
    ).fetchall()


@respx.mock
def test_first_version_is_the_baseline_and_the_next_one_is_diffed(
    synced: psycopg.Connection, client: httpx.Client
) -> None:
    serve(V1, V2)
    first = check_source(synced, client, source(api_version="2026-11-18"), MAX)
    assert first.result == "changed" and first.changes == 0
    assert stored(synced) == []

    second = check_source(synced, client, source(api_version="2026-11-18"), MAX)
    assert second.result == "changed" and second.changes == 2
    assert stored(synced) == [
        (
            "additive",
            "low",
            "POST /v1/charges: endpoint added",
            "spec_diff",
            "accepted",
            "2026-11-18",
            f"{SPEC_URL}#/paths/~1v1~1charges/post",
            '"post": {"responses": {"200": {"description": "ok"}}}',
            "POST",
            "/v1/charges",
            None,
            True,
        ),
        (
            "breaking",
            "high",
            "GET /v1/customers/{customer}: response field `rate` removed",
            "spec_diff",
            "accepted",
            "2026-11-18",
            f"{SPEC_URL}#/paths/~1v1~1customers~1{{customer}}/get/responses/200/content/application~1json/schema/"
            "properties/rate",
            '"rate": {"type": "integer"}',
            "GET",
            "/v1/customers/{customer}",
            "response.rate",
            True,
        ),
    ]


@respx.mock
def test_going_back_and_forth_stores_each_transition_once(synced: psycopg.Connection, client: httpx.Client) -> None:
    serve(V1, V2, V1)
    for _ in range(3):
        check_source(synced, client, source(), MAX)
    rows = synced.execute("select change_type, summary from api_changes order by summary").fetchall()
    # V1 -> V2 removes `rate` and adds the endpoint. V2 -> V1 (a revert) adds `rate` back and removes the endpoint.
    assert len(rows) == 4
    assert ("breaking", "POST /v1/charges: endpoint removed") in rows


@respx.mock
def test_a_failing_diff_stores_nothing_and_is_retried(
    synced: psycopg.Connection, client: httpx.Client, monkeypatch: pytest.MonkeyPatch
) -> None:
    serve(V1, V2, V2)
    check_source(synced, client, source(), MAX)

    def broken(old: Any, new: Any) -> list[Any]:
        raise RuntimeError("bug")

    monkeypatch.setattr(check, "diff_specs", broken)
    outcome = check_source(synced, client, source(), MAX)
    assert outcome.result == "failed" and outcome.error == "spec diff failed: bug"
    assert synced.execute("select count(*) from source_snapshots").fetchone() == (1,)
    assert synced.execute("select health from sources").fetchone() == ("failing",)

    monkeypatch.undo()
    assert check_source(synced, client, source(), MAX).changes == 2


def test_long_quotes_are_cut_to_the_limit() -> None:
    assert cut_quote("x" * QUOTE_LIMIT) == ("x" * QUOTE_LIMIT, False)
    quote, truncated = cut_quote("x" * (QUOTE_LIMIT + 50))
    assert truncated and len(quote) == QUOTE_LIMIT and quote.endswith("…")
