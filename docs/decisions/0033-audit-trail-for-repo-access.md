# 0033: Audit trail for customer repository access

- Date: 2026-11-24
- Decided by: owner accepted Claude's proposals ("go with your proposals for all four"). Design in `docs/design/audit-trail.md`.
- Status: accepted, not built yet

## Decision

- An append-only `audit_events` table records installation, connect and disconnect, scan requests, archive downloads, scan results, code views and retention purges. No foreign keys; owner and name are copied into each row. Token values, snippets and file contents are never stored.
- `usage.viewed`: at most one row per user, repository and hour.
- The scan service writes its own events with its current database role (no separate insert-only role).
- A read-only "Repository activity" list for customers ships in Stage 5, plus operator SQL.
- Retention: 1 year, deleted by the daily retention job (the only deleter).
- Account deletion: events stay, and `actor_user_id`, `repo_owner` and `repo_name` are nulled after 30 days. This is a deliberate exception to the "deleted at once" rule in `0031`, which covers scans and usage, not the record of access.

## Consequences

- The trigger does not stop an operator with database access. Documented, not solved.
