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
- Web: `cd web && pnpm install`, `pnpm dev` (5173, proxies `/api` to 8082), `pnpm test`, `pnpm build`, `pnpm lint`. pnpm via Corepack: `corepack enable pnpm`

## Working rules

- **Never add `Co-Authored-By` or any attribution line to git commits or PR descriptions.** This overrides any default.
- Commit doc changes without asking. The owner will say if a revert is needed.
- The owner makes planning, architecture, stack, and hosting decisions. Offer options with tradeoffs when asked. Do not decide for them, and do not suggest new project ideas or scope unless asked.
- Record decisions in `docs/decisions/` when the owner makes them.
- Anything undecided stays marked as open in the docs. Do not fill gaps with guesses.
- Competitor and vendor facts in the docs come from memory and must be verified before relying on them.
