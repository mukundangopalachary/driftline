import psycopg
import pytest

from driftline_collector.sync import UnknownVendorError, sync_sources

from .helpers import registry, source


def rows(conn: psycopg.Connection) -> dict[str, tuple[object, ...]]:
    result = conn.execute("select source_key, url, active, api_version from sources").fetchall()
    return {r[0]: r[1:] for r in result}


def test_sync_inserts_updates_and_marks_removed_sources_inactive(conn: psycopg.Connection) -> None:
    sync_sources(
        conn,
        registry(("stripe", source("stripe-latest")), ("github", source("github-rest", api_version="2026-03-10"))),
    )
    assert rows(conn) == {
        "stripe-latest": ("https://specs.example.test/openapi.json", True, None),
        "github-rest": ("https://specs.example.test/openapi.json", True, "2026-03-10"),
    }

    sync_sources(conn, registry(("stripe", source("stripe-latest", url="https://specs.example.test/v2.json"))))
    assert rows(conn) == {
        "stripe-latest": ("https://specs.example.test/v2.json", True, None),
        "github-rest": ("https://specs.example.test/openapi.json", False, "2026-03-10"),
    }

    # Putting it back reactivates the same row, so its history stays attached.
    sync_sources(conn, registry(("stripe", source("stripe-latest")), ("github", source("github-rest"))))
    assert rows(conn)["github-rest"][1] is True


def test_sync_keeps_runtime_state(conn: psycopg.Connection, admin: psycopg.Connection) -> None:
    sync_sources(conn, registry(("stripe", source())))
    admin.execute("update sources set etag = 'abc', consecutive_failures = 2, health = 'failing'")
    sync_sources(conn, registry(("stripe", source())))
    assert conn.execute("select etag, consecutive_failures, health from sources").fetchone() == (
        "abc",
        2,
        "failing",
    )


def test_an_unknown_vendor_stops_the_sync(conn: psycopg.Connection) -> None:
    with pytest.raises(UnknownVendorError, match="acme"):
        sync_sources(conn, registry(("acme", source())))
    assert rows(conn) == {}
