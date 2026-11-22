"""Write spec-diff changes to api_changes and api_change_endpoints (one row per endpoint change, decisions/0022)."""

import hashlib
from dataclasses import dataclass
from datetime import date, datetime
from uuid import UUID

import psycopg

from .severity import severity
from .specdiff import SpecChange

QUOTE_LIMIT = 1000  # spec-diff quotes are cut here, the full text stays in the snapshot (collector-schema.md)
SUMMARY_LIMIT = 2000


@dataclass(frozen=True)
class SnapshotPair:
    source_id: UUID
    vendor_id: UUID
    source_url: str
    api_version: str | None
    from_snapshot_id: UUID
    to_snapshot_id: UUID


def dedup_key(pair: SnapshotPair, change: SpecChange) -> str:
    parts = [
        str(pair.vendor_id),
        str(pair.source_id),
        str(pair.from_snapshot_id),
        str(pair.to_snapshot_id),
        change.rule,
        change.method,
        change.path,
        change.field or "",
        change.pointer,
        change.quote_side,
    ]
    return hashlib.sha256("\x1f".join(parts).encode()).hexdigest()


def cut_quote(quote: str) -> tuple[str, bool]:
    if len(quote) <= QUOTE_LIMIT:
        return quote, False
    return quote[: QUOTE_LIMIT - 1] + "…", True


def store_spec_changes(
    conn: psycopg.Connection, pair: SnapshotPair, changes: list[SpecChange], detected_at: datetime
) -> int:
    """Insert the changes, skipping any already stored (same dedup key). Returns how many were new.

    Call inside the caller's transaction, so the snapshot and its changes are stored together or not at all.
    """
    if not changes:
        return 0
    today = detected_at.date()
    by_key = {dedup_key(pair, change): change for change in changes}
    rows = []
    for key, change in by_key.items():
        quote, truncated = cut_quote(change.quote)
        rows.append(
            (
                pair.vendor_id,
                pair.source_id,
                pair.from_snapshot_id,
                pair.to_snapshot_id,
                pair.api_version,
                change.change_type,
                _severity(change, today),
                change.summary[:SUMMARY_LIMIT],
                change.effective_date,
                _source_url(pair.source_url, change),
                quote,
                truncated,
                key,
                detected_at,
            )
        )
    new_ids: list[tuple[UUID, str]] = []
    with conn.cursor() as cur:
        # A Stripe monthly batch is thousands of rows, so send them pipelined instead of one round trip each.
        cur.executemany(
            """
            insert into api_changes (vendor_id, source_id, from_snapshot_id, to_snapshot_id, api_version,
                change_type, severity, summary, effective_date, source_url, source_quote, quote_truncated,
                classifier, status, dedup_key, detected_at)
            values (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 'spec_diff', 'accepted', %s, %s)
            on conflict (dedup_key) do nothing
            returning id, dedup_key
            """,
            rows,
            returning=True,
        )
        while True:
            row = cur.fetchone()
            if row is not None:
                new_ids.append((row[0], row[1]))
            if not cur.nextset():
                break
        cur.executemany(
            "insert into api_change_endpoints (api_change_id, http_method, path, field) values (%s, %s, %s, %s)",
            [(change_id, by_key[key].method, by_key[key].path, by_key[key].field) for change_id, key in new_ids],
        )
    return len(new_ids)


def _severity(change: SpecChange, today: date) -> str:
    return severity(change.change_type, change.effective_date, today)


def _source_url(url: str, change: SpecChange) -> str:
    """The spec URL plus a JSON pointer to the quoted fragment. For removals the pointer is into the older
    version (from_snapshot_id), since the fragment no longer exists in the current file."""
    return f"{url}#{change.pointer}"
