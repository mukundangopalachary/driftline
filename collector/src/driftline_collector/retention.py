"""Delete snapshot content older than a month, keeping the row (docs/design/collector-schema.md).

The newest snapshot of each source keeps its content however old it is, because the next diff needs a base.
"""

import psycopg

RETENTION = "30 days"


def purge_old_snapshot_content(conn: psycopg.Connection) -> int:
    cur = conn.execute(
        """
        update source_snapshots s
        set content_gzip = null, content_deleted_at = now()
        where s.content_gzip is not null
          and s.fetched_at < now() - %s::interval
          and s.id <> (
              select newest.id from source_snapshots newest
              where newest.source_id = s.source_id
              order by newest.fetched_at desc
              limit 1)
        """,
        (RETENTION,),
    )
    return cur.rowcount
