# Driftline

Driftline watches the third-party APIs your product depends on and tells you when a change affects the calls you actually make. It compares vendors' specs and changelogs, then matches each change against what you use, either declared by hand or found by scanning your repository.

Covered vendors today: GitHub, Stripe, OpenAI and Google Gemini. Repository scanning reads TypeScript only.

**Using Driftline:** see [docs/guide.md](docs/guide.md).

**Status:** pre-beta, in Stage 5 of [docs/plan.md](docs/plan.md). There is no hosted instance yet.

## Run it locally

Needs Docker, Java, Node with Corepack, and `uv`.

```sh
cp .env.example .env
scripts/gen-dev-keys.sh          # ES256 keys for login tokens
docker compose up -d             # Postgres, Redis, RabbitMQ
cd api && ./gradlew bootRun      # API on 8082, applies the migrations
cd web && pnpm install && pnpm dev   # web on 5173
```

Login needs a GitHub OAuth app (`GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET` in `.env`): setup in `docs/decisions/0011-plain-github-oauth-app.md`. The collector, scan service, alert email and repository scans each need a little more setup. All commands, including tests, the full Docker stack and the failure drills, are in [CLAUDE.md](CLAUDE.md).

## Layout

| Folder | What |
|---|---|
| `api/` | Spring Boot API: auth, projects, alerts, GitHub App, audit trail, owns all migrations |
| `scan/` | Spring Boot worker that scans repositories for vendor API calls |
| `collector/` | Python service that fetches vendor specs and changelogs |
| `web/` | React and TypeScript frontend |
| `docs/` | Product, architecture, plan, numbered decisions, designs, research |

Decisions behind each piece are in `docs/decisions/`.
