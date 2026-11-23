# 0026: Repo scan: TypeScript first, URL plus generated SDK tables, GitHub App, tarball download

- Date: 2026-11-22
- Decided by: owner (Stage 4 questions)
- Status: accepted

## Decision

| Question | Choice | Options considered |
|---|---|---|
| First language to scan | **TypeScript / JavaScript** | Python, Java, Go |
| Mapping code to vendor endpoints | **URL matching plus generated SDK tables** | URL strings only, hand-written tables, generated tables only |
| Repo access | **A GitHub App**, installed per repo, read-only contents, push webhooks | Adding the `repo` scope to the login OAuth app (read and write to every private repo) |
| Fetching repo code | **GitHub's tarball download API** for one commit | `git clone --depth 1` |

## What each choice means (Claude's notes)

- **URL matching:** string literals and template strings that look like vendor URLs or paths (for example `https://api.stripe.com/v1/customers` or `` `/v1/customers/${id}` ``) are matched against the paths in the vendor's spec, which the collector already stores.
- **Generated SDK tables:** a table per vendor SDK mapping method calls to endpoints (for example `stripe.customers.create` to `POST /v1/customers`). Generated, not hand-written: Stripe's and OpenAI's SDKs are generated from their OpenAPI specs, so their method names follow the specs. Checked on 2026-11-22: all three SDKs hold their mapping in machine-readable form, and 95 to 99% of their methods map to an endpoint in the stored spec (`research/sdk-endpoint-tables.md`).
- **GitHub App:** a second GitHub registration next to the login OAuth app (`0011`). The user installs it on chosen repos. It gives a short-lived installation token for reading contents and sends push webhooks for rescans (`plan.md` Stage 4). The owner registers it, like the OAuth app.
- **Tarball download:** the worker downloads one commit's archive over HTTPS and unpacks it into a temporary directory. No git runs, so nothing in the repo (hooks, submodules, LFS filters) can trigger anything. GitHub only, which matches GitHub App access.
- **Safety rules for untrusted repos**, whatever the fetch method: never run code from the repo (no install, no build), limit archive size, file count and scan time, skip symlinks pointing outside the directory, skip binaries and vendored folders such as `node_modules`, and delete the files after the scan.

## Accepted later, 2026-11-22 (owner: "your defaults sound reasonable")

- **Scan jobs:** one job at a time per worker, acknowledged only after the usage map is saved, so a job from a worker that dies goes back to the queue. 3 retries with increasing waits, then a dead-letter queue. A scan is identified by repo plus commit, so the same commit is not scanned twice.
- **Limits:** archive up to 200 MB, up to 50,000 files read, up to 10 minutes per scan. `node_modules`, `dist`, `build`, minified files and binaries are skipped.

## Still open

- Where RabbitMQ runs on free hosting. Owner, 2026-11-22: hosting is a topic for later.
- How the matcher combines declared usage with found usage. `architecture.md` already says alerts carry a confidence label (`declared`, `found in code`).

## Implemented (2026-11-22, Claude's notes)

- Queues: exchange `driftline.scan`; `scan.jobs`; `scan.retry.1` to `.3` wait 30 s, 2 min and 10 min (message TTL, then back to `scan.jobs`); `scan.dead` keeps jobs that failed every attempt. A message is the scan id.
- `scans.attempts` counts every start, so a job whose worker keeps dying also stops after 4 attempts.
- Archives: only source files the scanner reads are unpacked; at most 500 MB written per archive (against archive bombs, Claude's number); entries that are links, or would land outside the work folder, are skipped.
- The scan service reads the collector's stored specs to report paths in the spec's spelling.
- The scan service connects to Postgres with the main database user. Owner, 2026-11-22: "lets use that db itself, not an issue". No separate role, unlike the collector (`0019`).

## Changed 2026-11-23 (owner: option B)

- **"Scan now" always rescans** the default branch's current commit and replaces that commit's earlier result, even if it was scanned before. Reason: when Driftline improves (a new vendor, better tables), the code has not changed but the result would. Found when pulsedesk had to be rescanned by hand after Gemini support.
- Pushes and duplicate messages still follow the once-per-commit rule. A scan already queued or running is not queued twice.
- Options considered: a scanner version in the scan's identity (automatic rescans after upgrades), or keeping manual rescans.
