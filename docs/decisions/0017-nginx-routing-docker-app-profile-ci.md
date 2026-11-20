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

The GitHub OAuth app allows one callback URL, currently `http://localhost:5173/...` (`0011`). Through Nginx the API asks GitHub to return to `http://localhost:8081/api/auth/oauth2/callback/github`, so GitHub login on `:8081` fails until that URL is registered, either by editing the OAuth app or by creating a second one for the Docker stack. Not done. Everything else about the stack (pages, deep links, proxying, the redirect URL) was checked with curl.

## CI

- `.github/workflows/ci.yml`, GitHub Actions, on pushes to `main` and on pull requests.
- Jobs: `api` (`./gradlew build`, includes tests, uses Testcontainers on the runner's Docker), `web` (lint, format check, test, build), `images` (builds the compose `app` images).
- Action versions are pinned to majors (`checkout@v4`, `setup-java@v4`, `setup-gradle@v4`, `pnpm/action-setup@v4`, `setup-node@v4`). Written from memory of those actions. **Not run on GitHub yet.** The same commands pass locally. Java 27 availability in `setup-java` is unverified.

## Not decided

- Hosting, TLS, production images and registries, deploy step.
- Whether CI should block merging (branch protection).
