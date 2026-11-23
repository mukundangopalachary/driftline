# 0028: GitHub App: setup, and how an installation is tied to a user

- Date: 2026-11-23
- Decided by: owner (a GitHub App for repo access, `0026`); the verification model below is Claude's, owner can change it
- Status: accepted

## Setup (owner, done 2026-11-22 for development)

1. For local webhooks, open https://smee.io, click "Start a new channel", keep the URL. GitHub cannot reach localhost, and smee relays to it (GitHub's own guide uses it).
2. GitHub, Settings, Developer settings, GitHub Apps, New GitHub App:

| Field | Value |
|---|---|
| Homepage URL | `http://localhost:8081` (only shown on GitHub) |
| Callback URL | empty. "Request user authorization (OAuth) during installation" unticked |
| Setup URL | `http://localhost:8081/api/github/setup`, "Redirect on update" ticked |
| Webhook | Active. URL: the smee channel. Secret: `openssl rand -hex 32` |
| Repository permissions | Contents: Read-only. Metadata: Read-only (automatic). Nothing else |
| Events | Push |
| Where can it be installed | Only on this account |

3. On the app's page: note the App ID and the URL name (`github.com/apps/<slug>`), and generate a private key (a `.pem` download).
4. `.env`: `GITHUB_APP_ID`, `GITHUB_APP_SLUG`, `GITHUB_APP_WEBHOOK_SECRET` (the same secret as on GitHub), `GITHUB_APP_PRIVATE_KEY_B64` (`base64 -w0 key.pem`). The `.pem` is git-ignored (`*.pem`).
5. Forward webhooks while developing: `npx smee-client -u <smee URL> -t http://localhost:8081/api/github/webhook`.

Blank values mean the app is not set up: the Repositories section says so and everything else works.

## How the flow works

1. On a project page the user clicks "Connect GitHub". The API makes a one-time `state` (Redis, 15 minutes) holding the user and project, and sends the browser to `github.com/apps/<slug>/installations/new?state=...`.
2. The user picks repositories on GitHub. GitHub sends the browser to the Setup URL with `installation_id` and the `state`.
3. The API checks, in order:
   - the `state` exists and was made for the signed-in user (it is used up either way);
   - GitHub, asked as the app (`GET /app/installations/{id}` with the app JWT), knows the installation;
   - the installation is on a personal account (`User`), and that account's id is the signed-in user's GitHub id.
   Only then is it stored in `github_installations` (migration V8).
4. The user connects repositories from the installation. A repository can only be connected if GitHub lists it for one of the user's own verified installations. Connecting queues a scan of the default branch's current commit.
5. Pushes: a signed `push` webhook to a connected repository's default branch queues a scan of the pushed commit. Deleting the app (`installation` `deleted`) forgets the installation; its repositories stay, marked as without access.

**Why the account check:** GitHub's docs warn that the `installation_id` sent to the Setup URL can be spoofed. Without the check, a user could claim someone else's installation and read their code. GitHub suggests verifying with a user access token from the GitHub App. Driftline logs users in through its separate OAuth app (`0011`), so it has no such token. Instead it compares the installation's account with the signed-in user's own GitHub id, which the login stored.

**Webhooks** are accepted only with a valid `X-Hub-Signature-256` (HMAC-SHA256 of the raw body with the webhook secret, compared in constant time). They need no login and no CSRF token.

**Tokens:** the API and the scan service each sign a short app JWT (RS256, issuer the App ID, 9 minutes; GitHub allows up to 10) and exchange it for an installation token (valid an hour). GitHub issues the key as PKCS#1 (`BEGIN RSA PRIVATE KEY`); both services wrap it into PKCS#8 for Java. The scan service downloads `GET /repos/{owner}/{repo}/tarball/{sha}`, which redirects to a short-lived link, and streams it with the 200 MB limit (`0026`).

## Open (owner)

- **Organization installations** are refused for now ("Install the app on your personal account"). Accepting them safely needs a check that the user belongs to the organization (for example a user access token from the GitHub App, or org membership through the API).
- A public deployment needs a public Setup URL and webhook URL instead of localhost and smee (hosting is open).

## Decided by the owner (2026-11-23)

- The per-endpoint usage list found by scans is **shown to every user**, free and premium, for now (`0022` covers alert detail, not this list).
- No organization is needed: the app is installed on the owner's personal account.
