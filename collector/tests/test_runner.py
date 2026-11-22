from datetime import UTC, datetime, timedelta

import httpx
import psycopg
import respx

from driftline_collector.config import Settings
from driftline_collector.retention import purge_old_snapshot_content
from driftline_collector.runner import due_sources, run_once
from driftline_collector.sync import sync_sources

from .helpers import registry, source

SETTINGS = Settings(max_body_bytes=1_000_000)


def test_never_checked_sources_are_due_then_wait_for_their_interval(
    conn: psycopg.Connection, admin: psycopg.Connection
) -> None:
    reg = registry(("stripe", source("slow", interval_hours=6)), ("openai", source("fast", interval_hours=1)))
    sync_sources(conn, reg)
    now = datetime.now(UTC)
    assert {s.id for s in due_sources(conn, reg, now)} == {"slow", "fast"}

    admin.execute("update sources set last_checked_at = %s", (now - timedelta(hours=2),))
    assert {s.id for s in due_sources(conn, reg, now)} == {"fast"}


def test_inactive_sources_are_never_due(conn: psycopg.Connection) -> None:
    sync_sources(conn, registry(("stripe", source("old")), ("openai", source("current"))))
    reg = registry(("openai", source("current")))
    sync_sources(conn, reg)
    assert [s.id for s in due_sources(conn, reg, datetime.now(UTC))] == ["current"]


@respx.mock
def test_run_once_checks_due_sources_and_skips_the_rest(conn: psycopg.Connection) -> None:
    reg = registry(("stripe", source("a", url="https://specs.example.test/a.json")))
    sync_sources(conn, reg)
    respx.get("https://specs.example.test/a.json").mock(return_value=httpx.Response(200, content=b"{}"))
    with httpx.Client() as client:
        assert [o.result for o in run_once(conn, client, reg, SETTINGS)] == ["changed"]
        assert run_once(conn, client, reg, SETTINGS) == []  # not due again yet
        assert [o.result for o in run_once(conn, client, reg, SETTINGS, force=True)] == ["unchanged"]


def test_retention_removes_old_content_but_keeps_rows_and_the_newest_snapshot(
    conn: psycopg.Connection, admin: psycopg.Connection
) -> None:
    sync_sources(conn, registry(("stripe", source("a")), ("openai", source("b"))))
    insert = """
        insert into source_snapshots (source_id, fetched_at, content_sha256, size_bytes, content_gzip)
        select id, now() - %s::interval, %s, 2, '\\x7b7d' from sources where source_key = %s
    """
    admin.execute(insert, ("40 days", "a-old", "a"))
    admin.execute(insert, ("35 days", "a-newer-but-old", "a"))
    admin.execute(insert, ("1 day", "a-recent", "a"))
    admin.execute(insert, ("90 days", "b-only", "b"))  # old, but the newest of source b

    assert purge_old_snapshot_content(conn) == 2
    kept: dict[str, bool] = dict(
        conn.execute("select content_sha256, content_gzip is not null from source_snapshots").fetchall()
    )
    assert kept == {"a-old": False, "a-newer-but-old": False, "a-recent": True, "b-only": True}
