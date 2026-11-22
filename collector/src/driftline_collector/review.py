"""Review changes held for review (docs/decisions/0021). The reviewer is the owner, as operator, from the terminal.

Rows of one extracted change (one per endpoint, decisions/0022) are reviewed together as a group. Accepting can
correct the change type; severity is then worked out again by code. The hold reasons stay in `review_note`, with
the reviewer's note added after them.
"""

from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, date, datetime
from uuid import UUID

import psycopg

from .severity import severity

CHANGE_TYPES = ("breaking", "deprecation", "additive", "docs_only")


@dataclass(frozen=True)
class Group:
    ids: list[UUID]
    vendor: str
    source_key: str
    source_url: str
    change_type: str
    severity: str
    summary: str
    quote: str
    confidence: float | None
    effective_date: date | None
    review_note: str | None
    endpoints: list[str]

    @property
    def ref(self) -> str:
        """Short handle for the command line: the start of the group's first id."""
        return str(self.ids[0])[:8]


def pending_groups(conn: psycopg.Connection) -> list[Group]:
    rows = conn.execute(
        """
        select array_agg(c.id order by c.id), v.slug, s.source_key, c.source_url, c.change_type, c.severity,
               c.summary, c.source_quote, c.confidence, c.effective_date, c.review_note,
               array_remove(array_agg(coalesce(e.http_method || ' ', '') || e.path order by e.path), null),
               min(c.detected_at)
        from api_changes c
        join vendors v on v.id = c.vendor_id
        join sources s on s.id = c.source_id
        left join api_change_endpoints e on e.api_change_id = c.id
        where c.status = 'pending_review'
        group by c.llm_extraction_id, v.slug, s.source_key, c.source_url, c.change_type, c.severity, c.summary,
                 c.source_quote, c.confidence, c.effective_date, c.review_note
        order by min(c.detected_at), c.summary
        """
    ).fetchall()
    return [
        Group(
            ids=list(dict.fromkeys(r[0])),
            vendor=r[1],
            source_key=r[2],
            source_url=r[3],
            change_type=r[4],
            severity=r[5],
            summary=r[6],
            quote=r[7],
            confidence=float(r[8]) if r[8] is not None else None,
            effective_date=r[9],
            review_note=r[10],
            endpoints=list(r[11]),
        )
        for r in rows
    ]


def find_group(conn: psycopg.Connection, ref: str) -> Group:
    matches = [g for g in pending_groups(conn) if any(str(i).startswith(ref.lower()) for i in g.ids)]
    if not matches:
        raise LookupError(f"no pending change matches {ref!r}")
    if len(matches) > 1:
        raise LookupError(f"{ref!r} matches {len(matches)} pending changes, give more of the id")
    return matches[0]


def decide(
    conn: psycopg.Connection, group: Group, accept: bool, note: str | None = None, change_type: str | None = None
) -> int:
    """Accept or reject every row of the group. Returns the number of rows updated."""
    if change_type is not None and change_type not in CHANGE_TYPES:
        raise ValueError(f"change type must be one of {', '.join(CHANGE_TYPES)}")
    new_type = change_type or group.change_type
    new_severity = severity(new_type, group.effective_date, datetime.now(UTC).date())
    parts = [p for p in (group.review_note, f"reviewer: {note}" if note else None) if p]
    if change_type and change_type != group.change_type:
        parts.append(f"type corrected from {group.change_type}")
    with conn.transaction():
        cur = conn.execute(
            """
            update api_changes set status = %s, reviewed_at = now(), review_note = %s, change_type = %s,
                severity = %s, updated_at = now()
            where id = any(%s) and status = 'pending_review'
            """,
            (
                "accepted" if accept else "rejected",
                "; ".join(parts) or None,
                new_type,
                new_severity if accept else group.severity,
                group.ids,
            ),
        )
    return cur.rowcount


def describe(group: Group) -> str:
    lines = [
        f"[{group.ref}] {group.vendor} / {group.source_key}",
        f"  {group.change_type}, {group.severity}"
        + (f", confidence {group.confidence:.2f}" if group.confidence is not None else "")
        + (f", effective {group.effective_date}" if group.effective_date else ""),
        f"  {group.summary}",
        f"  why held: {group.review_note or '-'}",
        f"  endpoints ({len(group.endpoints)}): "
        + (", ".join(group.endpoints[:8]) or "none named")
        + (" ..." if len(group.endpoints) > 8 else ""),
        f"  source: {group.source_url}",
        "  quote:",
        *("    " + line for line in group.quote.splitlines()[:30]),
    ]
    return "\n".join(lines)


def interactive(
    conn: psycopg.Connection,
    ask: Callable[[str], str] = input,
    say: Callable[[str], None] = print,
) -> None:
    groups = pending_groups(conn)
    if not groups:
        say("Nothing is waiting for review.")
        return
    say(f"{len(groups)} changes waiting for review.\n")
    for number, group in enumerate(groups, 1):
        say(f"({number}/{len(groups)}) " + describe(group))
        while True:
            choice = ask("[a]ccept, [r]eject, [t] accept with another type, [s]kip, [q]uit: ").strip().lower()
            if choice in ("q", "quit"):
                return
            if choice in ("s", "skip", ""):
                break
            if choice in ("a", "r", "t"):
                change_type = None
                if choice == "t":
                    change_type = ask(f"type ({', '.join(CHANGE_TYPES)}): ").strip()
                    if change_type not in CHANGE_TYPES:
                        say("unknown type")
                        continue
                note = ask("note (optional): ").strip() or None
                decide(conn, group, accept=choice != "r", note=note, change_type=change_type)
                say("accepted\n" if choice != "r" else "rejected\n")
                break
            say("unknown choice")
