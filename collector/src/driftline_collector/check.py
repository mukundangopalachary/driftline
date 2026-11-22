"""Check one source: fetch it, store a snapshot when the content changed, and keep its health up to date.

Health rules (docs/design/collector-schema.md): `failing` after 1 failed check, `broken` after 3 in a row,
and `broken` at once when the content downloads but no longer parses (retrying will not fix a format change).
"""

import gzip
import hashlib
import json
import logging
from dataclasses import dataclass
from typing import Literal
from uuid import UUID

import httpx
import psycopg
import yaml

from .fetch import fetch
from .registry import SourceDef

log = logging.getLogger(__name__)

BROKEN_AFTER = 3


@dataclass(frozen=True)
class CheckOutcome:
    source_key: str
    result: Literal["unchanged", "changed", "failed"]
    snapshot_id: UUID | None = None
    error: str | None = None


def parse_error(body: bytes, fmt: str) -> str | None:
    """Return why the body does not parse in its declared format, or None when it does."""
    try:
        if fmt == "json":
            json.loads(body)
        elif fmt == "yaml":
            yaml.safe_load(body)
        else:
            body.decode("utf-8")
    except (ValueError, yaml.YAMLError) as exc:
        return f"does not parse as {fmt}: {exc}"[:500]
    return None


def check_source(conn: psycopg.Connection, client: httpx.Client, source: SourceDef, max_bytes: int) -> CheckOutcome:
    row = conn.execute(
        "select id, etag, last_content_sha256, consecutive_failures from sources where source_key = %s",
        (source.id,),
    ).fetchone()
    if row is None:
        raise LookupError(f"source {source.id} is not in the sources table. Run sync first.")
    source_id, etag, last_sha, failures = row

    result = fetch(client, source.url, etag, max_bytes)

    if result.outcome == "error":
        return _record_failure(conn, source.id, source_id, failures, result.error or "unknown error", broken=False)

    if result.outcome == "not_modified":
        _record_success(conn, source_id, etag=etag)
        return CheckOutcome(source.id, "unchanged")

    reason = parse_error(result.body, source.format)
    if reason:
        return _record_failure(conn, source.id, source_id, failures, reason, broken=True)

    sha = hashlib.sha256(result.body).hexdigest()
    if sha == last_sha:
        _record_success(conn, source_id, etag=result.etag)
        return CheckOutcome(source.id, "unchanged")

    with conn.transaction():
        snapshot = conn.execute(
            """
            insert into source_snapshots (source_id, fetched_at, content_sha256, etag, size_bytes, content_gzip)
            values (%s, now(), %s, %s, %s, %s)
            on conflict (source_id, content_sha256) do update set
                -- The content went back to an earlier version. Make that row the newest again and restore its
                -- content if retention had removed it, so the next diff has a base.
                fetched_at = excluded.fetched_at,
                etag = excluded.etag,
                content_gzip = excluded.content_gzip,
                content_deleted_at = null
            returning id
            """,
            (source_id, sha, result.etag, len(result.body), gzip.compress(result.body)),
        ).fetchone()
        assert snapshot is not None
        conn.execute(
            """
            update sources set etag = %s, last_content_sha256 = %s, last_checked_at = now(), last_changed_at = now(),
                last_success_at = now(), consecutive_failures = 0, last_error = null, health = 'ok', updated_at = now()
            where id = %s
            """,
            (result.etag, sha, source_id),
        )
    log.info("source %s changed, snapshot %s (%d bytes)", source.id, snapshot[0], len(result.body))
    return CheckOutcome(source.id, "changed", snapshot_id=snapshot[0])


def _record_success(conn: psycopg.Connection, source_id: UUID, etag: str | None) -> None:
    conn.execute(
        """
        update sources set etag = coalesce(%s, etag), last_checked_at = now(), last_success_at = now(),
            consecutive_failures = 0, last_error = null, health = 'ok', updated_at = now()
        where id = %s
        """,
        (etag, source_id),
    )


def _record_failure(
    conn: psycopg.Connection, key: str, source_id: UUID, failures: int, error: str, broken: bool
) -> CheckOutcome:
    failures += 1
    health = "broken" if broken or failures >= BROKEN_AFTER else "failing"
    conn.execute(
        """
        update sources set last_checked_at = now(), consecutive_failures = %s, last_error = %s, health = %s,
            updated_at = now()
        where id = %s
        """,
        (failures, error, health, source_id),
    )
    if health == "broken":
        # Until the Stage 3 notifier exists, the operator is told through the log.
        log.warning("source %s is BROKEN (%d failed checks in a row): %s", key, failures, error)
    else:
        log.info("source %s failed (%d in a row): %s", key, failures, error)
    return CheckOutcome(key, "failed", error=error)
