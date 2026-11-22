# 0017: Nginx routing, app containers and CI

- Date: 2026-11-20
- Decided by: owner asked for Nginx routing and CI. Everything below is Claude's choice, owner can change any.
- Status: accepted

## Nginx and containers

- Nginx serves the built frontend and proxies `/api/` to the API: one origin for the browser, as cookie auth and CSRF need (`0009`). Nothing else is proxied (Actuator stays internal).
- Nginx is built as its own image (`nginx/Dockerfile`, build context is the repo root): a Node stage builds `web/`, the Nginx stage copies `dist/`. The API has its own image (`api/Dockerfile`): Gradle build on a Java 27 JDK image, run on the JRE image as a non-root user.
- Both live under the compose **`app` profile**: `docker compose --profile app up -d --build`. Plain `docker compose up -d` still starts only Postgres and Redis, so the host dev loop (`bootRun`, `pnpm dev`) keeps working and does not clash on port 8082. This replaces the Stage 0 setup where Nginx ran in the default set.
- The API address is resolved per request by Nginx, so it starts even if the API is down (502 until the API is up).
- The API reads `.env` through `env_file`. Inside compose it points at `postgres` and `redis`, and `FRONTEND_URL` is `http://localhost:8081`.
- `packageManager` (`pnpm@12.21.0`) is now pinned in `web/package.json`, so the image and CI use the same pnpm. The lockfile gained the pnpm entry.

## Login through the Docker stack

Through Nginx the API asks GitHub to return to `http://localhost:8081/api/auth/oauth2/callback/github`. The GitHub OAuth app lists up to 10 redirect URIs (seen on the app's settings page, 2026-11-20), and wildcard matching lets any path under a listed URI through. So the owner added `http://localhost:8081` as a second redirect URI next to `http://localhost:5173`, and one app serves both setups. An earlier version of this record wrongly said an OAuth app has one callback URL.

## CI

- `.github/workflows/ci.yml`, GitHub Actions, on pushes to `main` and on pull requests.
- Jobs: `api` (`./gradlew build`, includes tests, uses Testcontainers on the runner's Docker), `web` (lint, format check, test, build), `images` (builds the compose `app` images).
- A `collector` job was added 2026-11-22 (Ruff, mypy, pytest via uv, `astral-sh/setup-uv@v6`, version from memory, unverified).
- Action versions are pinned to majors (`checkout@v4`, `setup-java@v4`, `setup-gradle@v4`, `pnpm/action-setup@v4`, `setup-node@v4`). Written from memory of those actions. **Not run on GitHub yet.** The same commands pass locally. Java 27 availability in `setup-java` is unverified.

## Not decided

- Hosting, TLS, production images and registries, deploy step.
- Whether CI should block merging (branch protection).

## Paused 2026-11-22 (owner)

The workflow file is removed until the owner says otherwise: GitHub Actions is disabled on the owner's account. It never ran. To bring it back, restore it from git: `git checkout 9f35838 -- .github/workflows/ci.yml` (the last commit that has it). Until then, run the checks locally (commands in `CLAUDE.md`).
