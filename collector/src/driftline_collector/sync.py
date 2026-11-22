"""Mirror sources.yml into the `sources` table (docs/design/collector-schema.md).

New entries are inserted, changed ones updated, and entries no longer in the file are marked inactive (not
deleted, so their history stays). Runtime state columns are never touched here.
"""

import logging

import psycopg

from .registry import Registry

log = logging.getLogger(__name__)


class UnknownVendorError(Exception):
    pass


def sync_sources(conn: psycopg.Connection, registry: Registry) -> None:
    with conn.transaction():
        slugs = {v.vendor for v in registry.vendors}
        rows = conn.execute("select slug, id from vendors where slug = any(%s)", (list(slugs),)).fetchall()
        vendor_ids = {slug: vid for slug, vid in rows}
        missing = sorted(slugs - vendor_ids.keys())
        if missing:
            raise UnknownVendorError(
                f"sources.yml names vendors that are not in the vendors table: {', '.join(missing)}. "
                "Add them with an api migration first (docs/decisions/0016)."
            )

        keys = []
        for vendor, source in registry.all_sources():
            keys.append(source.id)
            conn.execute(
                """
                insert into sources (source_key, vendor_id, kind, url, api_version, active)
                values (%s, %s, %s, %s, %s, true)
                on conflict (source_key) do update set
                    vendor_id = excluded.vendor_id,
                    kind = excluded.kind,
                    url = excluded.url,
                    api_version = excluded.api_version,
                    active = true,
                    updated_at = now()
                """,
                (source.id, vendor_ids[vendor], source.kind, source.url, source.api_version),
            )

        gone = conn.execute(
            """
            update sources set active = false, updated_at = now()
            where active and not (source_key = any(%s))
            returning source_key
            """,
            (keys,),
        ).fetchall()
        for (key,) in gone:
            log.info("source %s is no longer in sources.yml, marked inactive", key)
