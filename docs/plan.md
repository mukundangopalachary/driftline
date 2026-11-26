# Driftline: Staged Plan

> Status: DRAFT. Written by Claude from decisions so far. Stage order, scope, and exit criteria are suggestions for the owner to edit. No dates, because pace depends on the owner.

## Principles

1. **Riskiest first.** Biggest risks are alert quality and source coverage, not UI.
2. **End-to-end early.** Get a thin working path (vendor change to alert) before deepening any one part.
3. **Each stage ends with something usable and a clear exit check.**
4. **Hybrid rollout matches the decision:** declare (stage 1 of usage), then repo scan, then runtime observation.
5. **Add infrastructure when a stage needs it.** Do not stand up Kafka before the runtime stage.

## Stage overview

| Stage | Name | Outcome |
|---|---|---|
| 0 | Validate and scaffold | Evidence people want it, repo and local environment ready |
| 1 | Core skeleton | Auth, projects, declare APIs, UI shell on Postgres |
| 2 | Upstream collector (Tier 1) | Real vendor changes captured and classified for a few vendors |
| 3 | Impact matching and alerts | End-to-end alerts at vendor/version level. First usable product |
| 4 | Repo scan | Endpoint-level impact via RabbitMQ and scan service |
| 5 | Hardening and beta | Safe, observable, deployable for outside users |
| 6 | Runtime observation | Kafka and aggregator for traffic-metadata-based confidence |
| 7 | Expansion | More sources, vendors, and billing |

Stages 0 and 1 can overlap. Stage 6 is deliberately late and optional until users ask for it.

---

## Stage 0: Validate and scaffold

> Status: CLOSED 2026-11-18. Validation skipped by owner (`decisions/0003-skip-stage-0-validation.md`). Scaffold done and verified. Hosting direction still open, can wait.

**Goal:** Confirm the pain is real and set up a place to build.

**Work**
- ~~Run the validation plan in `product.md`: list 10 contacts, talk to at least 5, ask for a recent API-change incident.~~ Skipped, see `decisions/0003-skip-stage-0-validation.md`.
- Check for direct competitors in this niche. Done, see `competitors.md`.
- ~~Manual pilot: hand-watch about 5 APIs for one friendly team for 2 weeks and see if alerts get acted on.~~ Skipped, see `decisions/0003-skip-stage-0-validation.md`.
- Scaffold: monorepo (decided, `decisions/0004-monorepo.md`), Docker Compose with Postgres and Nginx. Done.

**Decisions needed**
- ~~Repo layout~~ decided: monorepo, see `decisions/0004-monorepo.md`
- ~~Java framework~~ decided: Spring Boot, see `decisions/0005-spring-boot.md` (build tool: Gradle, `decisions/0001-gradle-java-build-tool.md`)
- ~~Frontend framework on Vite~~ decided: React, see `decisions/0002-react-frontend-framework.md`
- Hosting direction (can wait, but affects Docker choices)

**Exit criteria**
- ~~At least 3 people describe a real incident or near-miss~~ Skipped
- ~~At least 1 alert from the manual pilot was acted on~~ Skipped
- `docker compose up` brings up Postgres and Nginx. Verified 2026-11-18: Postgres healthy, Nginx `/healthz` returns 200 on host port 8081 (8080 was taken by another local container). Since Stage 1 Nginx is in the `app` profile, see `decisions/0017`

**Risks:** Skipping validation because building feels more productive. The owner chose to skip it (`decisions/0003-skip-stage-0-validation.md`).

---

## Stage 1: Core skeleton

> Status: CLOSED 2026-11-20 except that CI has not run on GitHub yet. Auth leftovers moved to the TODO list at the end of this file.

> Progress 2026-11-18: `api/` and `web/` scaffolded and verified. **Auth flow built**: GitHub OAuth login, ES256 JWT access tokens and refresh tokens in httpOnly cookies, CSRF, revocation and blacklist in Redis, rate limit, logout and logout-all, plus the frontend sign-in, sign-out and silent refresh. 32 API tests and 10 web tests pass. Verified with real GitHub login by the owner (2026-11-20). **Projects built** (2026-11-20): schema, API, project list and declare screens (`decisions/0016`). API and web tests pass (49 and 19). Declared versions are validated per vendor and may be unknown, 3 projects per user max. **Nginx routing, API and web images, and CI written** (`decisions/0017`). The stack was checked with curl through Nginx on 8081. CI has not run on GitHub yet. GitHub login through 8081 needs its callback URL registered. Owner confirmed in the browser (2026-11-20) that signing in and adding vendors to a project works.

**Goal:** A logged-in user can create a project and declare the APIs and versions they use.

**Work**
- API service (Java): auth, projects, declared dependencies (vendor, API version)
- Postgres schema v1: users, projects, vendors, declared usage
- Frontend (Vite): login, project list, declare-dependencies screen
- Nginx routes frontend and API. Done (`decisions/0017`)
- Basic CI: build, test, lint. Written (`decisions/0017`), not yet run on GitHub

**Decisions needed**
- ~~Auth approach~~ decided: GitHub OAuth, see `decisions/0006-github-oauth-auth.md`. JWT access tokens (1 day) with refresh tokens (30 days, Redis and Postgres), revocation and a Redis blacklist (`0009`, `0012`), plain OAuth app (`0011`). Signing: ES256 with Docker secrets (`0015`). Refresh token: opaque base64, replaced at expiry, httpOnly cookie (`0009`). CSRF token, forced logout on excessive requests (`0009`). The 14-day inactivity rule is deferred to near the end of the project. Dev keys via openssl in git-ignored `.env` (`0015`). Refresh token hashed in storage, both tokens in httpOnly cookies, Spring Security CSRF, 300 req/min forced-logout limit, 7 revocation triggers (`0009`). Rate limit applies to authenticated endpoints only. Rate counters live in Redis (`0012`). Still open: key rotation
- ~~Schema conventions~~ decided: `0013`. Migration tool: Flyway, `decisions/0007-flyway-migrations.md`
- ~~Vendor registry shape~~ decided: curated table seeded by migration, `decisions/0016`. Stage 2 may extend it

**Exit criteria**
- Create account, project, and declare 3 vendors end to end through the UI
- Everything runs in Docker locally
- Migrations repeatable from empty database

**Risks:** Over-building auth, billing, or admin screens early.

---

## Stage 2: Upstream collector (Tier 1)

> Progress 2026-11-22: decisions made for first vendors (`0018`), handoff (`0019`), registry format (`0020`), LLM provider and its rules (`0021`), tiers (`0022`). Collector tables written as migration V5 (`design/collector-schema.md`), with constraint tests, and a dev script for the collector's own database role, checked against the local database. **Collector started** (2026-11-22, `collector/`): loads and validates `sources.yml`, syncs it into `sources`, fetches with ETag, stores compressed snapshots on change, tracks health (failing, broken), purges old snapshot content. 32 tests against real Postgres. Checked live against GitHub, Stripe and OpenAI: first run stored 4 snapshots, repeat run got 304 for all. **Spec diff built** (2026-11-22, `design/spec-diff.md`): breaking, deprecation and additive rules, noise rules, severity by code, changes stored with the snapshot in one transaction. Replaying GitHub's 2026-03-10 breaking changes gives the expected breaking records (exit criterion 3, checked by hand and as a test). OpenAI's enum-to-const commits give 0 changes. 63 tests. **LLM step, review command and Docker service built** (2026-11-22, `design/changelog-extraction.md`): new changelog entries go to Gemini (`gemini-2.5-flash`, Redis cache, 0.80/0.90 thresholds and checks). Held items are reviewed with `python -m driftline_collector review`. The collector runs as a compose service under the `app` profile. Replaying GitHub's 2026-03-10 changelog through the model gives the expected types. 76 tests. Stage 2 code is complete. What remains is the exit criterion of 2+ weeks of unattended running.

**Goal:** Reliably capture real changes from a few vendors.

**Work**
- Python collector service
- Curated source registry: spec URL, GitHub repo, changelog or feed per vendor
- Tier 1 sources: OpenAPI spec diff, GitHub releases and tags, SDK changelogs
- Change model in Postgres: type (breaking, deprecation, additive, docs-only), severity, affected endpoints or fields where known, effective date, source link and quoted source text
- Deterministic classification for spec diffs
- LLM extraction for unstructured changelog text, gated by a confidence score, with low-confidence items held for manual review
- Scheduler with conditional requests and polite frequency

**Decisions needed**
- ~~Registry format and where it lives~~ decided: YAML file in the repo, `decisions/0020`
- ~~How the collector writes to the Java side~~ decided: direct Postgres writes from Python, Java reads, `decisions/0019`
- First 3 vendors (prefer ones with public OpenAPI specs). Decided: GitHub, Stripe and OpenAI (`decisions/0018`). Research in `research/vendor-sources.md`
- LLM provider: decided, Google Gemini API, `decisions/0021`. Faster model now, thin wrapper, response cache, confidence threshold 0.80 (0.90 for breaking) decided. No vector store for now, LLM cache in Redis. Output storage open

**Exit criteria**
- 3 vendors monitored for 2+ weeks without manual fixes
- Every stored change links to original source text
- Replaying a known historical breaking change produces the expected classification
- Source breakage (404, format change) is detected, not silent

**Risks:** Noisy diffs (cosmetic changes), vendors moving URLs, LLM misclassification. This stage decides whether alert quality is achievable.

---

## Stage 3: Impact matching and alerts

> Progress 2026-11-22: decisions `0024` and `0025`. **Built:** migration V6 (alerts, deliveries, mutes, plan and alert mode). Login asks for `user:email` and stores the GitHub primary verified address. The matcher runs every 5 minutes inside the API (vendor and version level, only changes found after the declaration, one alert per project per change). The notifier sends Resend email and Slack (digest, high-immediate, immediate per plan and choice; daily digest and 7-day reminders at 08:00 UTC; every send recorded, failed sends retried up to 5 times). The dashboard on the project page shows alerts grouped by vendor and type, with endpoint detail for premium, upcoming deadlines, acknowledge, snooze, per-vendor mute, alert mode and Slack webhook. 81 API tests, 22 web tests. **Not done yet:** a real email to a real inbox (Resend key in `.env`, then the first real change), and pilot feedback.

**Goal:** Close the loop with declared usage. First end-to-end product.

**Work**
- Impact matcher: join declared usage with classified changes (vendor and version level)
- Alert model with confidence label (`declared`)
- Notifier: email first, then one more channel (Slack or webhook)
- Dashboard: change feed, alert list, deadline view for deprecations and sunsets
- Alert controls: acknowledge, snooze, mute per vendor

**Decisions needed**
- ~~Matcher and notifier as separate services or inside the API~~ decided: inside the API, polling Postgres (`decisions/0024`)
- ~~Alert deduplication and grouping rules~~ decided (`decisions/0025`)
- ~~Digest vs immediate alerts~~ decided: digest by default for free, high-severity immediate for premium, user can choose (`decisions/0025`). Email via Resend (Brevo dropped, see 0025), second channel Slack incoming webhook
- ~~Where alert emails go, which modes free users get~~ decided: GitHub primary verified email; free users get digest or high-immediate, all-immediate is premium (`decisions/0025`)

**Exit criteria**
- A real vendor change produces a real alert to a real inbox
- Duplicate or repeated alerts are suppressed
- Pilot users from Stage 0 try it and give feedback

**Risks:** Vendor-level alerts alone may feel like a changelog feed. Expect this and move on to Stage 4.

---

## Stage 4: Repo scan (RabbitMQ and scan service)

> Progress 2026-11-22: decisions `0026` (TypeScript, URL plus generated SDK tables, GitHub App, tarball, retries and limits) and `0027` (tree-sitter). SDK tables checked to be generatable (`research/sdk-endpoint-tables.md`). **Built in `scan/`:** native tree-sitter build script, the scanner (imports, clients, aliases, class fields, SDK calls through generated tables, vendor URLs with HTTP method, file and line), the repository walker with the 0026 limits and skip rules, and the SDK table generator with tables for `stripe` 23.2.0, `openai` 7.62.0 and Octokit 18.0.0 (95 to 100% match the specs). 16 tests. **Then (same day):** migration V7 (repositories, scans, found usage), RabbitMQ in Compose, the scan worker (one job at a time, ack after save, 3 delayed retries then `scan.dead`, one scan per repo and commit), safe archive extraction, and the scan service in Docker. 22 scan tests, including two exit criteria: a worker killed mid-scan loses no job, and the same commit is not scanned twice. Smoke-tested through the Docker stack. **GitHub App connection built** (2026-11-23, `decisions/0028`): migration V8, Connect GitHub with a one-time state and an account check against spoofed installations, repository picker, scan of the default branch on connect and on signed push webhooks, tarball download in the scan service, Repositories section with scan status and usage by file and line. 92 API tests (10 for GitHub against a fake GitHub that checks the app JWT), 25 scan tests, 27 web tests. **Gemini added** (`decisions/0029`). **Endpoint-level matching built** (2026-11-23, `decisions/0030`): alerts for changes that touch an endpoint or model the code uses, labelled `code`, with file and line (migration V10); declared vendors still alert at vendor level; "Scan now" always rescans (0026, option B). **Exit criteria checked 2026-11-23:**
- *Scan a real repo, usage for at least 2 vendors:* met. mfts/papermark (commit `ed19717`, 1,379 files) through the Docker pipeline: 35 usages, 24 Stripe and 11 OpenAI, each with file and line. Compared line by line with a text search: all real calls found, no false positives (the text search itself missed 2 and wrongly counted 1). Needed the two-pass, cross-file scan added the same day (`decisions/0027`).
- *Alert includes file and line:* met by **replaying** Stripe's real 2026-11-18 release (spec `2026-10-28` to `2026-11-18`, source `replay-stripe-2026-11-18`, inactive) through the collector's diff: 2,225 changes, of which 33 touch endpoints papermark calls and became `code` alerts with 209 code locations. The 22 changes on the same paths that papermark does not call (subscription create and cancel) correctly did not alert. A live vendor change has not happened yet.
- *A killed worker loses no job; same repo twice, same result:* met by tests (`ScanWorkerTests`, `RepoScannerTests`).
- Replay data in the dev database: the papermark repository on the `chocolate` project, the replay source, and its 33 alerts. Remove when no longer useful.
- Found while checking: papermark's chat uses Vercel's AI SDK (`@ai-sdk/openai`), which the scanner does not recognize yet (open).

**Goal:** Endpoint-level impact: "you call the removed endpoint, here is the file and line."

**Work**
- RabbitMQ in Docker Compose
- GitHub app integration (read-only repo access)
- API enqueues scan jobs, scan service (Java worker) pulls, scans, writes usage map, acks, then pulls the next
- Static analysis for one target language and a small set of vendors, mapping SDK calls and URLs to endpoints
- Usage map in Postgres with confidence label (`found in code`)
- Rescan on push (webhook) and on demand
- Matcher upgraded to endpoint-level impact

**Decisions needed**
- ~~First scan target language~~ decided: TypeScript / JavaScript (`decisions/0026`)
- ~~How the SDK-to-endpoint mapping is built and maintained~~ decided: URL matching plus SDK tables generated from the SDKs and specs (`decisions/0026`)
- ~~Clone and cleanup strategy for untrusted repos~~ decided: GitHub tarball download, never run repo code, delete after scan. Access through a GitHub App (`decisions/0026`)
- ~~Retry, dead-letter, and idempotency policy for scan jobs~~ decided: ack after save, 3 retries then dead letter, one scan per repo and commit (`decisions/0026`)

**Exit criteria**
- Scan a real repo and correctly find usage for at least 2 vendors
- Alert includes file and line reference
- Killing a worker mid-scan loses no jobs, and the job is retried
- The same repo scanned twice produces the same usage map

**Risks:** Static analysis misses (dynamic URLs, wrapper layers) cause false negatives. Security review friction over repo access. Scan time and consumer timeouts for large repos.

---

## Stage 5: Hardening and beta

> Progress 2026-11-23: decisions `0031` (metadata plus snippets, secrets masked, 30-day retention) and `0032` (managed free tiers per service; providers, always-on work, domain and backups open). **Built and committed:** code snippets with secret masking and the 30-day retention job (V11); least-privilege environment per Compose service; system metrics at internal `/actuator/prometheus`, a 5-minute self-check that emails `OPS_ALERT_EMAIL`, structured JSON logs. **Not yet deployed:** the last commit (metrics, self-check, JSON logs) has not been rebuilt into the running Docker stack (`docker compose --profile app up -d --build`). **Backup and restore test (2026-11-24):** `scripts/backup-postgres.sh` (pg_dump to git-ignored `backups/`) and `scripts/restore-test.sh` (restore into a scratch DB, compare row counts of all 20 tables, drop it); passes on dev data. Local only: off-site backups still open in `0032`. Stack rebuild skipped by the owner. **Failure drills (2026-11-24, `scripts/drills/`, need the app profile up):** `kill-scan-worker.sh` passes (job redelivered, one scan row, queues empty); `fill-queue.sh` passes (1000-job backlog drains, malformed job dead-lettered, real scan succeeds); `break-vendor-source.sh` is written but its result was not seen, so **unverified**. Not drilled: Postgres, Redis or RabbitMQ going down. **Audit trail for repo access built (2026-11-24, `decisions/0033`, `design/audit-trail.md`):** V12 `audit_events`, hooks in API and scan service, activity list on the project page; account-deletion nulling waits for account deletion. **Onboarding and docs built (2026-11-24):** "Get started" checklist on the project page (`web/src/onboarding`), root `README.md`, `docs/guide.md`. **Rate limits on the auth endpoints built (2026-11-24, see TODO).** Stack rebuilt and running on the latest build (V12 applied, JSON logs seen). **Security checklist reviewed by the owner 2026-11-24** (`docs/security-checklist.md`, deferred items listed there). **Owner moved on to Stage 6 on 2026-11-24 without closing Stage 5's exit criteria. Still open from Stage 5:** deployment (`0032` choices), restore test on the hosted database, 3 beta users for 2+ weeks, checklist review. CI has never run: it is disabled on the owner's account and the workflow was removed (`cf14028`); do not push `.github/` for now. **Owner asked to pause before moving on** (2026-11-23).
> Also open from Stage 4: Vercel AI SDK (`@ai-sdk/*`) is not recognized by the scanner; dev data from the papermark replay (repository on project `chocolate`, source `replay-stripe-2026-11-18`, its 33 alerts) can be removed.

**Goal:** Safe and observable enough for outside users.

**Work**
- Scan worker isolation: read-only, never execute repo code, size and time limits, ephemeral disk
- Secrets handling for tokens and credentials
- Observability: structured logs, metrics (queue depth, scan duration, collector success rate), alerting on the system itself
- Failure drills: kill workers, break a vendor source, fill queue
- Backups and restore test for Postgres
- Rate limits, input validation, audit trail for access to customer repos
- Deployment: choose hosting, CI/CD, TLS
- Documentation and onboarding flow

**Decisions needed**
- ~~Hosting and environments~~ direction decided: managed free tiers per service (`decisions/0032`). Providers, always-on work, domain and backups open
- ~~Data retention and deletion policy for scanned data~~ decided: 30 days, newest scan always kept, deleted on disconnect or account deletion (`decisions/0031`)
- ~~Privacy stance for customer code~~ decided: metadata plus snippets, secrets masked (`decisions/0031`)

**Exit criteria**
- Restore from backup tested
- Failure drills pass with no data loss
- 3 external users on the beta for 2+ weeks
- Security checklist reviewed

---

## Stage 6: Runtime observation (Kafka and aggregator)

> Progress 2026-11-25: decisions in `decisions/0034`. **Built:** migrations V13 (project API keys) and V14 (rollups); API key create, list and revoke; ingest endpoint `POST /api/ingest/v1/batches` (strict shape, server-side path cleaning, 120 batches a minute per key, 503 when Kafka is down); Kafka (KRaft, single node) in Compose; `aggregator/` service (reads `runtime.batches`, dedupes by batch id, hourly rollups plus endpoint last seen and Deprecation/Sunset, daily retention job), tested against real Postgres and Kafka including restarts and duplicate delivery; run end to end through Nginx once. **Not built yet:** the TypeScript client library, a web panel for API keys, showing runtime usage in the dashboard, "seen in traffic" labels on alerts, an exit-criteria run with one real application.

**Goal:** Highest-confidence usage from real traffic metadata.

**Work**
- Kafka in Docker Compose
- Collection method for runtime metadata (SDK, log ingestion, or proxy; open in `architecture.md`). Metadata only, no bodies.
- Aggregator service (Java) consumes events, rolls up per endpoint and version: call counts, last seen, versions
- Capture `Deprecation` and `Sunset` headers seen in traffic
- Alerts prioritized and labeled by `seen in traffic`

**Decisions needed**
- ~~Collection method and its security and PII posture~~ decided: client library, metadata only (`decisions/0034`)
- ~~Retention and rollup windows~~ decided, Claude's choice: Kafka 7 days, hourly rollups 30 days, daily 13 months (`0034`)
- ~~Whether volume justifies a time-series store~~ no: Postgres (`0034`). Kafka kept; whether it fits the hosting is open

**Exit criteria**
- One real application sends metadata and produces a rolled-up usage map
- Alerts show traffic volume and last-seen
- Aggregator survives restarts without losing or double-counting beyond documented limits

**Risks:** Heaviest trust ask. Optional until users request it.

---

## Stage 7: Expansion

**Goal:** Grow coverage and monetize.

**Candidates (pick by demand)**
- Tier 2 and 3 sources: changelog feeds, docs-page diffing with headless browser, vendor emails, status pages
- Assisted vendor-source discovery
- More vendors and more scan languages
- Issue-tracker integration (create ticket per deprecation with deadline)
- Billing and plans. Tier intent decided (free grouped by type, premium per endpoint), `decisions/0022`
- Optional public API-change feed as a growth channel

---

## Cross-cutting concerns (every stage)

- **Tests:** deterministic parts (spec diff, matching) get thorough tests. LLM extraction gets an evaluation set of real changelogs with expected output.
- **Source links:** every claim traceable to original upstream text.
- **Low noise:** track precision of alerts, and treat false positives as bugs.
- **Docs:** record each decision in `docs/decisions/` as it is made.
- **Commit docs with changes.**

## Open items carried from `architecture.md`

- ~~Collector-to-Java handoff method~~ decided, `decisions/0019`
- Matcher and notifier placement
- ~~Scan worker safety limits and idempotency~~ limits and idempotency per `0026` (tested); container hardening added 2026-11-26: read-only root, memory-backed `/tmp` and `/work`, all capabilities dropped, no-new-privileges, 2 GB memory and 512 process limits. Service starts under it; a real scan under it is **unverified** (drills need the papermark repo in the dev DB)
- RabbitMQ consumer timeout and heartbeat for long scans
- Runtime collection method
- First scan language

---

## TODO (later, not tied to a stage yet)

Auth leftovers from Stage 1. Details in `decisions/0009-jwt-sessions.md`. The owner picks when and where each one goes.

- **14-day inactivity rule.** Owner deferred it to near the end of the project. Includes the definition of a "visit" and daily activity tracking.
- ~~**Account deletion.**~~ Built, `decisions/0035`. Endpoint and a confirm step in the UI. The database already cascades to tokens and projects, and the revoke-all call exists. Overlaps with the Stage 5 retention and deletion policy.
- ~~**Manual revoke tool.**~~ Built as `scripts/revoke-user.sh LOGIN` (Claude's choice, no admin role or screen; owner can change). Sets the Redis access-token cutoff and deletes the user's refresh tokens. Not audited, and it only reaches the Compose stack it runs against.
- ~~**Purge expired refresh tokens.**~~ Built (daily job), `decisions/0035`. Old rows stay in Postgres until the user logs out. Needs a scheduled cleanup.
- ~~**Rate limits on unauthenticated endpoints.**~~ Built 2026-11-24 (`AuthRateLimitFilter`): per client IP, 30 a minute (`driftline.rate-limit.auth-requests-per-minute`) on OAuth login and callback, refresh and logout; 429 with `Retry-After`. Claude's choices, owner can change: the IP comes from Nginx's `X-Real-IP`, so the API must only be reachable through Nginx (as in Compose); Redis down means 503. Account lockout and per-account limits are not built.

Other loose ends:

- CI has not run on GitHub. Push, then fix anything it finds.
- Vendors with no verified version format (Twilio, SendGrid, Slack), and OpenAI's rule needs a firmer source (`decisions/0016`).
- Postgres 16 vs 18 and Java 27 vs LTS 25 are open.
- Hosting is open.
