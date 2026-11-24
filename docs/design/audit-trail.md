# Audit trail for customer repository access

> Status: **accepted** as proposed (`decisions/0033`), built 2026-11-24, see the end of `decisions/0033` for gaps. Stage 5 item "audit trail for access to customer repos" (`plan.md`). The OPEN markers below were all resolved by taking the proposal.

## Why

Driftline reads customer source code (`0028`, `0031`). A security review, or a customer asking "who looked at my repo and when", needs a record that answers it without reading logs. Logs rotate and are not queryable by customer or repository. The trail is a table.

## What counts as access

Anything that lets Driftline or a person read repo content or change what Driftline may read. Not audited: login, project edits, alert delivery (other concerns).

| Action | Written by | Actor | Where it happens today |
|---|---|---|---|
| `installation.linked` | api | user | `GithubInstallService.complete` |
| `installation.removed` | api | github (webhook) | `RepositoryService.onUninstall` |
| `repository.connected` | api | user | `RepositoryService.connect` |
| `repository.disconnected` | api | user | `RepositoryService.remove` (also deletes its scans, `0031`) |
| `scan.requested` | api | user (rescan) or github (push webhook) | `RepositoryService.rescan`, `onPush` |
| `archive.downloaded` | scan | system | `GithubArchiveSource` after the installation token is minted and the tarball is saved. Carries commit, byte count |
| `scan.finished` / `scan.failed` | scan | system | `ScanWorker.process` |
| `usage.viewed` | api | user | `RepositoryService.usage` (returns snippets of customer code) |
| `scan_data.purged` | api | system | `ScanRetention` (row counts only) |

Installation tokens are minted once per scan inside `archive.downloaded`, so there is no separate token event.

**OPEN: `usage.viewed`.** It is the only event that records a person reading code fragments, which is what a customer cares about, but it fires on every dashboard load. Options: (a) log every view, (b) at most one row per user, repository and hour, (c) skip it. Proposal: (b).

## Table

One migration (API owns migrations, `0013`). Names follow `0013`.

```
audit_events
  id             uuid pk
  created_at     timestamptz not null default now()
  action         text not null, check in the list above
  actor_type     text not null, check in ('user','system','github')
  actor_user_id  uuid null            -- set when actor_type = 'user'
  project_id     uuid null
  repository_id  uuid null
  repo_owner     text null            -- copied, so the row stays readable after the repository is deleted
  repo_name      text null
  scan_id        uuid null
  commit_sha     text null
  detail         jsonb not null default '{}'   -- small facts only: bytes, file counts, row counts, webhook ref
```

- **No foreign keys** on `project_id`, `repository_id`, `scan_id`, `actor_user_id`. Disconnecting a repository must not delete the record that it was connected (`0013` rule 6 says choose `on delete` deliberately: here the answer is "never cascade"). Cost: ids can dangle, which is why owner and name are copied.
- Indexes: `(repository_id, created_at desc)`, `(project_id, created_at desc)`.
- **Never stored:** token values, snippet text, file contents, query strings. `detail` is written by code from fixed keys, not from request or repo text. A test asserts that no event carries a field outside an allowlist.
- **Append-only:** a trigger rejects `update` and `delete` on the table, except from the retention job (below). Reason: a trail the same service can quietly edit proves little. This does not stop an operator with database access, and is documented as such.

## Writers

- **api:** writes in the same transaction as the action it records, so an action never happens without its row. Failure to write fails the action.
- **scan service:** it already writes `scans` and `found_usage` to the main database (verify the role it uses). It inserts `archive.downloaded` right after the download and `scan.finished` or `scan.failed` with the result. If the audit insert fails after a download, the scan fails and is retried by the existing retry path. The alternative (scan publishes events to the API through RabbitMQ) adds a queue and a loss case for no gain.
- **OPEN: scan write path.** Same database role as today (proposal) or a separate limited role that can only insert into `audit_events`.

## Reading

- **Operator:** SQL, plus a documented query in `docs/`. Enough for beta.
- **Customer:** a read-only "Repository activity" list on the project page (action, actor, time, commit), for repositories the user owns through the project. **OPEN: whether this ships in Stage 5 or waits for a user to ask.** Proposal: API endpoint and a small panel, since "show customers who accessed their code" is the point of the feature.
- No export, no edit, no delete endpoint.

## Retention and account deletion

**OPEN, both are owner decisions** and they pull against `0031` ("disconnecting or deleting the account deletes scans and usage at once").

- Retention: proposal 1 year, then deleted by the daily retention job (the one place allowed to delete).
- Account deletion: options (a) keep rows but null `actor_user_id`, `repo_owner` and `repo_name` after 30 days, (b) delete the user's project rows at once, (c) keep everything for the retention period. Proposal: (a). The audit record that Driftline read a repo should outlive the repo's data, but should not hold names forever.

## Tests

- Each action in the table writes exactly one row with the right actor (API tests with Testcontainers; scan tests for the two scan-side events).
- Rollback: if the action fails, no row.
- Append-only trigger rejects update and delete.
- Allowlist test for `detail` keys; secrets (a token-shaped string in a repo name or ref) never appear.
- Disconnecting a repository keeps its events and its copied owner and name.

## Not in scope

Runtime (Stage 6) access records, a tamper-proof external log (hash chaining, write-once storage), alerting on unusual access, per-customer log export.
