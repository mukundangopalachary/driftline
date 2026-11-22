# 0023: Collector stack (Python)

- Date: 2026-11-22
- Decided by: owner for the first six; Claude for the rest, delegated ("u decide the rest"), owner can change any.
- Status: accepted

## Owner's picks

| Area | Choice |
|---|---|
| Python | 3.15 (final released 2026-10-09, verified) |
| Package and environment manager | uv |
| Style | synchronous |
| HTTP client | httpx |
| Postgres access | psycopg 3 with plain SQL (no ORM, so the schema is described only once, by the `api` Flyway migrations) |
| Data shapes and validation | Pydantic |

## Claude's choices (delegated)

- **YAML:** PyYAML with `safe_load`, then the result is validated by a Pydantic model of `sources.yml`. The collector never writes the YAML, so a comment-preserving parser is not needed.
- **Spec diff: written in-house**, over the parsed JSON, with `$ref` resolution. Reasons: the noise rules (OpenAI wording edits, enum-to-const rewrites) and the severity table (`design/collector-schema.md`) are Driftline's own logic, so they have to live in our code anyway. No Go binary in the image. Diffs are tested with saved spec fixtures. Scope starts narrow: operations added or removed, parameters, request and response properties, required flags, enum values, `deprecated` flags. Revisit an existing tool such as `oasdiff` if the in-house diff misses too much (its current state and licence were not checked).
- **Scheduling: one long-running process with its own loop.** About once a minute it asks Postgres which sources are due (`last_checked_at` plus the source's `poll_interval` from the YAML) and checks them one after another. State is in the database, so a restart picks up where it left off, and running one source at a time means no overlapping runs. A `run-once` command does a single pass, for tests and for running by hand. No scheduler library.
- **Gemini client:** Google's official Python SDK, behind the thin wrapper (`0021`). The package name and its structured-output support are checked when it is added.
- **Redis client:** redis-py.
- **Tests:**
  - pytest.
  - Testcontainers for Python with real Postgres and Redis, matching the Java side. The test setup applies the `api` migration files (`api/src/main/resources/db/migration/V*.sql`) in version order, so the collector is always tested against the real schema (`0019`). This works because the migrations are plain SQL. If a migration ever uses a Flyway-only feature, switch to running the Flyway Docker image.
  - respx to fake HTTP responses for httpx.
  - Saved spec fixtures: small hand-trimmed excerpts for unit tests, plus real spec pairs (the ones measured in `research/vendor-sources.md`) for a slower test.
- **Lint and format:** Ruff (both in one tool).
- **Type checking:** mypy, with the Pydantic plugin.
- **CI:** a `collector` job added to `.github/workflows/ci.yml` when the code exists (Ruff, mypy, pytest). The workflow is paused for now, see `0017`.

## Implemented (2026-11-22)

- Ruff line length set to 120 (SQL strings).
- `pydantic-settings` added to read settings from the environment and the repo's `.env`, in keeping with the Pydantic choice.
- Testcontainers' Postgres module is imported from `testcontainers.community.postgres` (the old path is deprecated in 4.15).
- Versions resolved by uv on 2026-11-22 and locked in `collector/uv.lock` (Python 3.15.2).
- Spec diff written in-house as planned, no extra library (`design/spec-diff.md`). Change rows are inserted with psycopg `executemany` so a large Stripe batch is not one round trip per row.

- Added for the LLM step: `google-genai` (Google's official SDK, as decided) and `redis` (redis-py). Locked in `uv.lock`.
- Docker: `collector/Dockerfile` (uv 0.13.9 build stage, `python:3.15-slim`, non-root user), and a `collector` compose service under the `app` profile. It starts after the API is healthy, because the API applies the migrations.

## Not decided here

- Exact library versions (pinned in the uv lockfile when added).
