import gzip
import json

import httpx
import psycopg
import pytest
import respx

from driftline_collector.check import check_source
from driftline_collector.sync import sync_sources

from .helpers import SPEC_URL, registry, source

SPEC_A = json.dumps({"openapi": "3.0.0", "paths": {"/v1/customers": {"get": {}}}}).encode()
SPEC_B = json.dumps({"openapi": "3.0.0", "paths": {"/v1/customers": {"get": {}, "post": {}}}}).encode()
MAX = 1_000_000


@pytest.fixture
def client() -> httpx.Client:
    return httpx.Client()


@pytest.fixture
def synced(conn: psycopg.Connection) -> psycopg.Connection:
    sync_sources(conn, registry(("stripe", source())))
    return conn


def state(conn: psycopg.Connection) -> tuple[object, ...]:
    row = conn.execute("select etag, health, consecutive_failures, last_error is not null from sources").fetchone()
    assert row is not None
    return row


def snapshots(conn: psycopg.Connection) -> list[bytes]:
    result = conn.execute("select content_gzip from source_snapshots order by fetched_at").fetchall()
    return [gzip.decompress(r[0]) for r in result]


@respx.mock
def test_first_fetch_stores_a_snapshot_then_the_etag_makes_the_next_one_cheap(
    synced: psycopg.Connection, client: httpx.Client
) -> None:
    route = respx.get(SPEC_URL).mock(return_value=httpx.Response(200, content=SPEC_A, headers={"ETag": '"v1"'}))
    outcome = check_source(synced, client, source(), MAX)
    assert outcome.result == "changed" and outcome.snapshot_id is not None
    assert snapshots(synced) == [SPEC_A]
    assert state(synced) == ('"v1"', "ok", 0, False)

    route.mock(return_value=httpx.Response(304))
    assert check_source(synced, client, source(), MAX).result == "unchanged"
    assert route.calls.last.request.headers["If-None-Match"] == '"v1"'
    assert len(snapshots(synced)) == 1


@respx.mock
def test_same_content_without_an_etag_is_detected_by_hash(synced: psycopg.Connection, client: httpx.Client) -> None:
    respx.get(SPEC_URL).mock(return_value=httpx.Response(200, content=SPEC_A))
    assert check_source(synced, client, source(), MAX).result == "changed"
    assert check_source(synced, client, source(), MAX).result == "unchanged"
    assert len(snapshots(synced)) == 1


@respx.mock
def test_new_content_adds_a_snapshot(synced: psycopg.Connection, client: httpx.Client) -> None:
    route = respx.get(SPEC_URL).mock(return_value=httpx.Response(200, content=SPEC_A, headers={"ETag": '"v1"'}))
    check_source(synced, client, source(), MAX)
    route.mock(return_value=httpx.Response(200, content=SPEC_B, headers={"ETag": '"v2"'}))
    assert check_source(synced, client, source(), MAX).result == "changed"
    assert snapshots(synced) == [SPEC_A, SPEC_B]
    assert state(synced)[0] == '"v2"'


@respx.mock
def test_content_going_back_to_an_earlier_version_becomes_the_newest_snapshot(
    synced: psycopg.Connection, client: httpx.Client, admin: psycopg.Connection
) -> None:
    route = respx.get(SPEC_URL)
    for body in (SPEC_A, SPEC_B):
        route.mock(return_value=httpx.Response(200, content=body))
        check_source(synced, client, source(), MAX)
    # Pretend retention already removed version A's content.
    admin.execute(
        "update source_snapshots set content_gzip = null, content_deleted_at = now() where content_sha256 = "
        "(select content_sha256 from source_snapshots order by fetched_at limit 1)"
    )
    route.mock(return_value=httpx.Response(200, content=SPEC_A))
    assert check_source(synced, client, source(), MAX).result == "changed"
    newest = synced.execute("select content_gzip from source_snapshots order by fetched_at desc limit 1").fetchone()
    assert newest is not None and gzip.decompress(newest[0]) == SPEC_A


@respx.mock
def test_failures_go_failing_then_broken_after_three_and_recover(
    synced: psycopg.Connection, client: httpx.Client
) -> None:
    route = respx.get(SPEC_URL).mock(return_value=httpx.Response(500))
    expected = ["failing", "failing", "broken"]
    for count, health in enumerate(expected, start=1):
        assert check_source(synced, client, source(), MAX).result == "failed"
        assert state(synced)[1:3] == (health, count)

    route.mock(return_value=httpx.Response(200, content=SPEC_A))
    check_source(synced, client, source(), MAX)
    assert state(synced) == (None, "ok", 0, False)


@respx.mock
def test_network_errors_count_as_failures(synced: psycopg.Connection, client: httpx.Client) -> None:
    respx.get(SPEC_URL).mock(side_effect=httpx.ConnectError("no route"))
    outcome = check_source(synced, client, source(), MAX)
    assert outcome.result == "failed" and "ConnectError" in (outcome.error or "")
    assert state(synced)[1] == "failing"


@respx.mock
def test_content_that_no_longer_parses_is_broken_at_once(synced: psycopg.Connection, client: httpx.Client) -> None:
    respx.get(SPEC_URL).mock(return_value=httpx.Response(200, content=b"<html>moved</html>"))
    assert check_source(synced, client, source(), MAX).result == "failed"
    assert state(synced)[1:3] == ("broken", 1)
    assert snapshots(synced) == []


@respx.mock
def test_a_body_over_the_limit_is_refused(synced: psycopg.Connection, client: httpx.Client) -> None:
    respx.get(SPEC_URL).mock(return_value=httpx.Response(200, content=b"x" * 2000))
    outcome = check_source(synced, client, source(), 1000)
    assert outcome.result == "failed" and "over 1000" in (outcome.error or "")
    assert snapshots(synced) == []


def test_the_collector_role_cannot_delete_or_read_users(conn: psycopg.Connection) -> None:
    with pytest.raises(psycopg.errors.InsufficientPrivilege):
        conn.execute("select count(*) from users")
    with pytest.raises(psycopg.errors.InsufficientPrivilege):
        conn.execute("delete from sources")
