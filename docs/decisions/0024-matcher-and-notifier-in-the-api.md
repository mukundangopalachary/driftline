# 0024: Impact matcher and notifier run inside the API, polling Postgres

- Date: 2026-11-22
- Decided by: owner (Stage 3 questions 1 and 2: "opt A", "opt A")
- Status: accepted

## Decision

- **Where:** the impact matcher and the notifier are scheduled jobs inside the Spring Boot API, not separate services and not in the Python collector.
- **How the API learns a change landed:** it polls Postgres every few minutes for accepted changes it has not matched yet. Changes rejected or still held for review are never matched. A held change that is accepted later is matched on the next poll.

## Options considered

1. Inside the API (chosen). Nothing new to deploy, which suits free hosting. Reuses the JPA models.
2. A separate Java service. Cleaner separation, but one more service to host.
3. Inside the collector. It would need to read `users` and projects, which goes against the collector role's narrow grants (`0019`).

For the trigger: polling (chosen), simple and safe across restarts, against Postgres `LISTEN/NOTIFY`, which is near instant but loses messages sent while the API is down.

## Consequences (Claude's notes)

- Alerts can arrive up to one poll interval late. Claude's default is 5 minutes, changeable in config.
- If the API runs as more than one instance later, the jobs must not run twice. A Postgres advisory lock or a "claimed" column handles that. Not needed with one instance.
- Resolves the open items in `architecture.md`: "whether impact matcher and notifier are separate services" and "how Java learns a change landed".
