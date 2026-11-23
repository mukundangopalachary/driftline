# 0031: What scans keep from customer code, and for how long

- Date: 2026-11-23
- Decided by: owner (Stage 5 questions: "metadata + snippets", "keep 30 days"); secret masking is Claude's proposal, owner can change it
- Status: accepted, built 2026-11-23

## Decision

- **Metadata plus snippets.** Scans keep vendor, endpoint, file path, line and model names, plus **a few lines of code around each call** (1 to 3), so alerts and the dashboard can show the code. Options considered: metadata only.
- **30 days.** Usage from older scans is kept 30 days, then deleted. The newest successful scan of each repository is always kept. Disconnecting a repository, or deleting the account, deletes its scans and usage at once. Options considered: newest scan only, keep until removed.

## Secret masking (Claude's proposal)

Snippets and URL text are customer code and may contain credentials. Before anything is stored:

- strings that look like credentials are masked, for example `sk_live_...`, `sk-...`, `AIza...`, `ghp_...`, `github_pat_...`, `xoxb-...`, JWT-shaped tokens, and the value after `Bearer `;
- URL query strings are dropped from stored URL text (`?key=...` is never kept).


## Consequences (Claude's notes)

- The database holds fragments of customer code. A security review will ask what, where and for how long: this record is the answer.
- Alert locations (`alert_locations`) keep file and line as evidence after scan usage is deleted. Whether they keep the snippet too is open.

## Implemented (2026-11-23)

- Migration V11: `found_usage.snippet` (at most 2,000 characters).
- Scan service: each hit keeps the line before, the line and the line after, each cut to 200 characters, passed through `SecretMasker` (Stripe, OpenAI and Anthropic, Google, GitHub and Slack key shapes, JWTs, `Bearer` values, and `key = "..."` assignments with credential-like names). Stored URL text has no query string or fragment.
- API: a daily job (03:30 UTC) deletes the usage of scans finished more than 30 days ago, except the newest successful scan of each repository. Scan rows stay. The usage list returns snippets; the dashboard shows them on request.
- Scans made before this change have no snippets until the repository is scanned again ("Scan now").
