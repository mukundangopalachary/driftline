# Security checklist (Stage 5)

> Status: **written 2026-11-24 by Claude from the code and decisions; reviewed by the owner 2026-11-24** (instruction: "review, tick off everything"). Reviewing does not close the open lines: they are listed under Review as deferred. The Stage 5 exit criterion is "security checklist reviewed". Each line says what exists and where, or that it is open. "Tested" means an automated test; "not verified" means nobody ran it for real. Facts about the deployed system cannot be filled in until deployment (`decisions/0032`).

## Sign-in and sessions

| Item | State |
|---|---|
| Login only through GitHub OAuth, no passwords stored | Done (`0006`, `0011`) |
| Access and refresh tokens in httpOnly cookies, ES256 JWT, keys from Docker secrets | Done, tested (`0009`, `0015`) |
| CSRF: cookie plus header, also enforced for cookie-authenticated requests | Done, tested including on a real port (`CsrfEnforcementFilter`, `BrowserCsrfTests`) |
| Token revocation and blacklist | Done, Redis (`0012`) |
| Rate limit per signed-in user (revokes all tokens when exceeded) | Done, tested (`RateLimitFilter`) |
| Rate limit per IP on login, callback, refresh, logout | Done 2026-11-24, tested (`AuthRateLimitFilter`). Depends on Nginx setting `X-Real-IP` and the API not being reachable directly |
| Purge of expired refresh tokens | **Open** (plan TODO) |
| Sign out one compromised user (operator tool) | **Open** (plan TODO) |
| Inactivity expiry, account deletion | **Open** (plan TODO) |

## Customer code and GitHub access

| Item | State |
|---|---|
| GitHub App with read access to chosen repositories only, personal accounts only | Done (`0028`) |
| Webhook accepted only with a valid HMAC signature | Done, tested (`GithubWebhookController`) |
| Installation id from the setup redirect checked against GitHub before it is stored | Done, tested |
| Archives treated as untrusted (path traversal, links, size) | Done, tested (`ArchiveExtractor`) |
| Repository code is never executed; scanning is parsing only | Done (`0026`, `0027`) |
| Size, file-count and time limits per scan; temporary folder deleted afterwards | Done, tested (`ScanProperties`, `ScanWorker`) |
| Secrets masked in stored snippets and URLs; 30-day retention; deleted on disconnect | Done, tested (`0031`, `SecretMasker`, `ScanRetention`) |
| Audit trail of every access, append-only, kept 1 year | Done, tested (`0033`). Does not stop someone with database admin rights |
| Scan worker container sandboxing (read-only filesystem, no network except GitHub and the broker, resource limits) | **Open**: Compose gives it least-privilege secrets only; no container hardening beyond that |

## Secrets and configuration

| Item | State |
|---|---|
| `.env`, keys and `*.pem` git-ignored | Done (`.gitignore`) |
| Each Compose service gets only the variables it reads | Done (`docker-compose.yml`, commit `1e99c38`) |
| Collector connects as its own limited database role | Done, tested (`0019`) |
| Dev defaults (`driftline_dev` passwords, published database ports) | **Must not reach production.** Production values and unpublished ports are a deployment task |
| The dev GitHub App private key file in the repository folder | Git-ignored, development only. Production needs its own app and key |

## Data and availability

| Item | State |
|---|---|
| Postgres backup and restore test | Done locally 2026-11-24 (`scripts/restore-test.sh`). Off-site backups and a restore from them are **open** (`0032`) |
| Failure drills (kill scan worker, fill queue) | Passed locally. Break-a-source drill written, result **not verified**. Database, Redis or broker outage **not drilled** |
| Metrics, self-check email to the operator, JSON logs | Built. Metrics endpoint tested but **not verified live** |

## Network and deployment

| Item | State |
|---|---|
| Nginx does not route `/actuator`; API port not published in Compose | Done |
| TLS, domain, HTTP security headers (HSTS, CSP) | **Open** (deployment) |
| Dependency and image vulnerability scanning | **Open**: not run |
| CI on GitHub | **Open**: never run |

## Model-specific risk

Vendor changelog text goes to a language model (`0021`). A hostile or odd changelog could try to steer the answer. Mitigations in place: severity is computed by code, never by the model; each extracted change must quote the source word for word and name endpoints that exist in the vendor's spec, or it is held for human review; nothing is dropped silently. Not measured: how often the model is wrong (no evaluation set yet).

## Review

- Reviewed by: owner, 2026-11-24. Claude recorded the review from the owner's instruction; the owner gave no per-item notes.
- **Deferred, not done** (carried to later work, still marked open above): purge of expired refresh tokens; operator tool to sign out a compromised user; inactivity expiry and account deletion (with the audit-trail name nulling of `0033`); scan worker container hardening; dependency and image vulnerability scanning; CI on GitHub (disabled on the owner's account, workflow removed in `cf14028`); TLS, domain and security headers, production secrets and unpublished database ports (all deployment, `0032`); off-site backups and a restore from them; drills for database, Redis and broker outages; drill 2 result.
- Items accepted as risks: none stated by the owner beyond deferring the above.
