"""Decide which sources are due and check them, one after another (docs/decisions/0023).

State lives in Postgres, so a restart carries on where it left off, and one source at a time means no overlap.
"""

import logging
import threading
from datetime import UTC, datetime

import httpx
import psycopg

from .check import CheckOutcome, check_source
from .config import Settings
from .registry import Registry, SourceDef
from .retention import purge_old_snapshot_content

log = logging.getLogger(__name__)


def due_sources(conn: psycopg.Connection, registry: Registry, now: datetime) -> list[SourceDef]:
    rows = conn.execute("select source_key, last_checked_at from sources where active").fetchall()
    last_checked: dict[str, datetime | None] = dict(rows)
    due = []
    for _, source in registry.all_sources():
        checked = last_checked.get(source.id)
        if checked is None or checked + source.poll_interval <= now:
            due.append(source)
    return due


def run_once(
    conn: psycopg.Connection,
    client: httpx.Client,
    registry: Registry,
    settings: Settings,
    force: bool = False,
) -> list[CheckOutcome]:
    sources = [s for _, s in registry.all_sources()] if force else due_sources(conn, registry, datetime.now(UTC))
    outcomes = []
    for source in sources:
        try:
            outcomes.append(check_source(conn, client, source, settings.max_body_bytes))
        except psycopg.Error:
            log.exception("database error while checking %s", source.id)
            raise
    purged = purge_old_snapshot_content(conn)
    if purged:
        log.info("removed content of %d snapshots older than the retention period", purged)
    return outcomes


def run_forever(
    conn: psycopg.Connection,
    client: httpx.Client,
    registry: Registry,
    settings: Settings,
    stop: threading.Event,
) -> None:
    log.info("collector started, %d sources", len(registry.all_sources()))
    while not stop.is_set():
        outcomes = run_once(conn, client, registry, settings)
        if outcomes:
            summary = ", ".join(f"{o.source_key}={o.result}" for o in outcomes)
            log.info("checked %d sources: %s", len(outcomes), summary)
        stop.wait(settings.loop_interval_seconds)
    log.info("collector stopped")
