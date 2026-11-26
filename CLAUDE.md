# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

# Driftline

API changelog watcher. Watches third-party APIs a team depends on, diffs their specs/changelogs, and alerts when a change affects the customer's actual usage. Product project, not a learning project.

## Docs (read before working)

- `docs/product.md`: problem, users, non-goals, risks
- `docs/architecture.md`: services, data flow, diagram, open items
- `docs/plan.md`: staged plan (stage 0 to 7)

## Stack (decided)

- Java: API, scan service (worker), aggregator, and the rest of the backend. Built with Gradle (`docs/decisions/0001-gradle-java-build-tool.md`). Spring Boot (`docs/decisions/0005-spring-boot.md`), latest versions, JPA (`0010`). Auth is GitHub OAuth (`0006`, plain OAuth app `0011`) with JWT, ES256, Docker secrets (`0009`, `0015`). Migrations: Flyway (`0007`)
- Python: upstream collector only. Python 3.15, uv, sync, httpx, psycopg 3 (plain SQL), Pydantic, pytest with Testcontainers, Ruff, mypy (`docs/decisions/0023-collector-stack.md`). Writes Postgres directly (`0019`), sources in `collector/sources.yml` (`0020`), Gemini behind a thin wrapper (`0021`)
- Vite.js with React and TypeScript: frontend (`docs/decisions/0002-react-frontend-framework.md`, `0008`)
- PostgreSQL: main database. Redis: JWT blacklist, refresh-token cache, rate-limit counters, and the collector's LLM response cache (`0012`, `0021`)
- RabbitMQ: scan jobs. Kafka: runtime events (stage 6, later)
- Nginx reverse proxy, Docker

## Decisions already made

- Usage detection is hybrid, built in stages: declare, then repo scan, then runtime observation
- Runtime path uses a separate aggregator service, not the scan service
- CVE catalog is a non-goal
- Postgres is the system of record. No further datastore until a measured problem needs one. One exception, chosen by the owner: Redis for the JWT blacklist, refresh-token cache, rate-limit counters and the LLM response cache (`docs/decisions/0012-redis-token-blacklist.md`). No vector store for now (`0021`)
- Schema conventions: `docs/decisions/0013-schema-conventions.md`. Frontend stack: `docs/decisions/0014-frontend-stack.md`
- Vendor registry: curated table seeded by migration, declared usage per project (`docs/decisions/0016-vendor-registry-and-declared-usage.md`)
- Monorepo, one folder per service: `api/`, `scan/`, `aggregator/`, `collector/`, `web/`. Compose and `nginx/` at root (`docs/decisions/0004-monorepo.md`)

## Commands

- Infra: `docker compose up -d` (Postgres 5432, Redis 6379, RabbitMQ 5672 with its UI on 15672). Full stack in Docker: `docker compose --profile app up -d --build` (API, collector, scan service, and Nginx serving the web build on host 8081; `docs/decisions/0017`). Repositories connected through the GitHub App are downloaded from GitHub; others come from `scan/archives/OWNER/NAME/SHA.tar.gz`. `docker compose down` stops it, volumes kept
- Dev keys: `scripts/gen-dev-keys.sh` writes ES256 keys into git-ignored `.env`. Copy `.env.example` to `.env` for other values
- Collector DB role (dev): set `COLLECTOR_DB_PASSWORD` in `.env`, start the API once (migrations), then `scripts/create-collector-role.sh`. Safe to rerun
- Alert email uses Resend: set `RESEND_API_KEY` in `.env` (`docs/decisions/0025`). Without a verified domain it only delivers to the Resend account's own address. Without a key, email alerts are off and Slack still works. Matcher and notifier run inside the API (`0024`)
- Repo scans need the GitHub App (`docs/decisions/0028`): `GITHUB_APP_*` in `.env`. Push webhooks in development: `npx smee-client -u <smee URL> -t http://localhost:8081/api/github/webhook`
- GitHub login needs an OAuth app: setup in `docs/decisions/0011-plain-github-oauth-app.md`, then set `GITHUB_CLIENT_ID` and `GITHUB_CLIENT_SECRET` in `.env`
- API: `cd api && ./gradlew test` (needs Docker, uses Testcontainers), `./gradlew bootRun` (port 8082, needs compose up)
- Collector: `cd collector && uv sync`, `uv run pytest` (needs Docker), `uv run ruff check .`, `uv run mypy src tests`. Run against the local DB: `uv run python -m driftline_collector run-once` (`--all` forces every source), `run` for the loop. Needs the collector role (above). `uv run python -m driftline_collector diff OLD.json NEW.json` prints the changes between two local spec files (no database). `review` goes through LLM changes held for review (`--list`, `--accept ID`, `--reject ID`). `extract FILE --vendor V [--heading H]` runs the LLM on a local changelog (uses quota: free tier allows 20 calls a day). Needs `GEMINI_API_KEY` in `.env`. In Docker the collector is the `collector` service of the `app` profile
- Scan service: `scripts/build-tree-sitter.sh` once (native tree-sitter libraries into `scan/native/`, `docs/decisions/0027`), then `cd scan && ./gradlew test`. `scripts/generate-sdk-tables.sh` regenerates the SDK method tables from pinned npm packages and checks them against the specs in the local DB (`docs/research/sdk-endpoint-tables.md`)
- Runtime paths: `scripts/generate-path-templates.py` regenerates the vendors' spec paths used by the runtime library and the ingest endpoint (`decisions/0034`). Needs the dev DB with the collector's snapshots
- Operator sign-out: `scripts/revoke-user.sh GITHUB_LOGIN` signs one user out everywhere (no argument lists logins)
- Backups: `scripts/backup-postgres.sh` dumps the dev DB to `backups/`; `scripts/restore-test.sh` restores into a scratch DB and compares row counts
- Failure drills: `scripts/drills/{kill-scan-worker,fill-queue,break-vendor-source}.sh` (app profile up; they restart services and plant temporary rows)
- Aggregator: `cd aggregator && ./gradlew test` (needs Docker: Postgres and Kafka). Kafka runs in `docker compose up -d` (host port 29092); the ingest endpoint and aggregator need it. Project API keys: `POST /api/projects/{id}/api-keys` (shown once)
- Web: `cd web && pnpm install`, `pnpm dev` (5173, proxies `/api` to 8082), `pnpm test`, `pnpm build`, `pnpm lint`. pnpm via Corepack: `corepack enable pnpm`
- Single tests: `./gradlew test --tests 'com.driftline.api.alert.AlertTests'` (append `.methodName` for one method; same in `scan/`), `uv run pytest tests/test_specdiff.py::test_name`, `pnpm exec vitest run src/alerts/Alerts.test.tsx`. Gradle skips unchanged test tasks: add `--rerun` to force

## Architecture (how the pieces connect)

```
collector (Python) --writes--> sources, source_snapshots, llm_extractions, api_changes (+ api_change_endpoints, models)
api (Spring Boot)  --reads changes, owns ALL Flyway migrations (api/src/main/resources/db/migration), runs the jobs
      matcher every 5 min: api_changes x (declared_usage | newest scan's found_usage) -> alerts (+ alert_locations)
      notifier: email (Resend) / Slack; digest + reminders 08:00 UTC
      GitHub App: install -> repositories -> ScanQueue publishes scan id to RabbitMQ (scan.jobs)
scan (Spring Boot) --consumes scan.jobs--> downloads tarball, scans TypeScript, writes scans + found_usage
client library --batch+key--> api /api/ingest/v1/batches --> Kafka runtime.batches --> aggregator --> runtime_hourly/_daily/_endpoints (decisions/0034)
web (React)        --/api via Nginx (8081) or Vite proxy (5173)
```

- **Collector** (`collector/src/driftline_collector/`): `runner` polls sources from `sources.yml`; `check` fetches (ETag, content hash), then for `openapi_spec` runs `specdiff` (Gemini's Google Discovery doc goes through `discovery.to_openapi` first) and for `changelog_markdown` sends new entries (`changelog.new_entries`) to Gemini via `extract`/`llm`. Snapshot plus its changes are stored in one transaction; a failed diff or LLM call stores nothing and the next check retries. Severity is code (`severity.py`), never the LLM. Connects as its own limited role `driftline_collector`.
- **API** (`api/src/main/java/com/driftline/api/`): `auth` (GitHub OAuth login -> ES256 JWT in httpOnly cookies; CSRF via `DRIFTLINE-XSRF` cookie + `X-DRIFTLINE-XSRF` header, enforced also for cookie-authenticated requests by `CsrfEnforcementFilter`), `project` (projects, declared usage), `alert` (`ImpactMatcher`, `AlertNotifier`, `AlertService` for the dashboard), `github` (installation verification, repositories, signed webhook, `ScanQueue`, `ScanRetention`), `user` (`AccountService`: account deletion, daily refresh-token purge and audit name nulling, `decisions/0035`), `audit` (`AuditService`, append-only `audit_events`, `decisions/0033`: record every access to customer repos; detail keys are allowlisted), `ops` (`SystemMetrics` at internal `/actuator/prometheus`, `SystemCheck` operator alerts). Data access is mostly plain SQL via `JdbcTemplate`; JPA only for users, projects, vendors.
- **Scan** (`scan/src/main/java/com/driftline/scan/`): `worker` (`ScanWorker` one job at a time, ack after save; retries through TTL queues `scan.retry.N`, then `scan.dead`; `ArchiveSource` = GitHub tarball with an installation token or `scan/archives`; `ArchiveExtractor` treats archives as untrusted), `analysis` (`RepoScanner` two passes: index files exporting clients or client-returning functions, then `FileAnalyzer` per file with tree-sitter; `SdkCatalog` loads `sdk/vendors.json` (hand-maintained) and `sdk/tables/*.json` (generated by `sdk/SdkTableGenerator`); `SecretMasker` masks snippets and URLs), `sdk` (table generator).
- **Web** (`web/src`): `lib/api.ts` (`apiFetch`: copies the CSRF cookie into the header, retries once after refresh on 401), `projects/`, `alerts/`, `repos/` (TanStack Query hooks + panels on `pages/ProjectPage.tsx`).
- Decisions behind each piece are in `docs/decisions/` (numbered; the code cites them as `decisions/00NN`). Research notes in `docs/research/`, designs in `docs/design/`.

## Gotchas

- Tests use Testcontainers (Postgres, Redis, RabbitMQ): Docker must be running. The collector and scan tests build their schema from the API's migration files, so a new migration is picked up everywhere.
- Scan tests and the scan service need the native tree-sitter libraries (`scripts/build-tree-sitter.sh`); the scan Dockerfile builds them itself.
- Spring Boot 4 is modular: `RestClient.Builder` needs `spring-boot-starter-restclient`, metrics need `spring-boot-starter-micrometer-metrics`, and tests need `@AutoConfigureMetrics` to see `/actuator/prometheus`.
- MockMvc skips the servlet error dispatch, so security behavior that depends on real error statuses or cookies is tested on a real port (`RealServerErrorTests`, `BrowserCsrfTests`). Do not set a session creation policy in `SecurityConfig`: it adds `SessionManagementFilter`, which clears the CSRF cookie on every other request.
- Docker Compose gives each service an explicit `environment:` list (least privilege, no `env_file`). A new setting must be added to the service's list in `docker-compose.yml`.
- `flyway_schema_history.version` is text: order by `installed_rank`, not `max(version)`.

## Working rules

- **Never add `Co-Authored-By` or any attribution line to git commits or PR descriptions.** This overrides any default.
- Commit doc changes without asking. The owner will say if a revert is needed.
- The owner makes planning, architecture, stack, and hosting decisions. Offer options with tradeoffs when asked. Do not decide for them, and do not suggest new project ideas or scope unless asked.
- Record decisions in `docs/decisions/` when the owner makes them.
- Anything undecided stays marked as open in the docs. Do not fill gaps with guesses.
- Competitor and vendor facts in the docs come from memory and must be verified before relying on them.
