# 0033: Audit trail for customer repository access

- Date: 2026-11-24
- Decided by: owner accepted Claude's proposals ("go with your proposals for all four"). Design in `docs/design/audit-trail.md`.
- Status: accepted, built 2026-11-24

## Decision

- An append-only `audit_events` table records installation, connect and disconnect, scan requests, archive downloads, scan results, code views and retention purges. No foreign keys; owner and name are copied into each row. Token values, snippets and file contents are never stored.
- `usage.viewed`: at most one row per user, repository and hour.
- The scan service writes its own events with its current database role (no separate insert-only role).
- A read-only "Repository activity" list for customers ships in Stage 5, plus operator SQL.
- Retention: 1 year, deleted by the daily retention job (the only deleter).
- Account deletion: events stay, and `actor_user_id`, `repo_owner` and `repo_name` are nulled after 30 days. This is a deliberate exception to the "deleted at once" rule in `0031`, which covers scans and usage, not the record of access.

## Consequences

- The trigger does not stop an operator with database access. Documented, not solved.

## Implemented (2026-11-24)

- Migration V12 (`audit_events`, append-only trigger; the retention job sets `driftline.audit_maintenance` for its own transaction). `api/.../audit/AuditService` (allowlisted detail keys, hourly dedupe of `usage.viewed`). Hooks in `GithubInstallService`, `RepositoryService` (connect, remove and uninstall inside a transaction), webhook push. Scan service: `ScanStore.audit` from `ScanWorker` (`archive.downloaded` only for downloads from GitHub, `scan.finished`, `scan.failed`). `GET /api/projects/{p}/repositories/{r}/activity` and a "Show activity" list on the project page. Retention: 1 year in `ScanRetention`; `scan_data.purged` is written when the 30-day purge deletes rows.
- **Not built:** the 30-day nulling of user and repository names after account deletion, because account deletion does not exist yet (plan TODO). Build it with that feature.
- **Known gaps:** `scan.finished` is written after the scan's own transaction commits, not inside it; if that insert fails the scan is retried, finds itself finished, and no event is written. `archive.downloaded` has no automated test (the worker tests use local archives); `GithubArchiveSourceTests` covers the download itself. Not yet rebuilt into the running Docker stack.
