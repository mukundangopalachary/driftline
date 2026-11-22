# SDK method to endpoint tables (Stage 4 research)

> Checked 2026-11-22 by Claude, against the latest npm packages and the specs the collector stored that day. Answers the "not verified yet" point in `decisions/0026`.

## Result

Each of the three JavaScript SDKs already holds its own method → endpoint information in machine-readable form, so the tables can be generated rather than written by hand.

| SDK (npm, latest on 2026-11-22) | Where the mapping lives | Methods found | Map to an endpoint in the stored spec | Spec operations reachable through the SDK |
|---|---|---|---|---|
| `stripe` 23.2.0 (built from spec `v2602`) | each resource class calls `this._makeRequest('POST', '/v1/customers/...')`; resources hang off the client as camelCase properties (`stripe.customers`, `stripe.billingPortal.sessions`) | 664 | 663 (99%) | 641 of 706 (90%) |
| `openai` 7.62.0 | each resource class calls `this._client.post('/chat/completions', ...)`; sub-resources are wired with `this.completions = new Completions(...)` | 388 | 383 (98%) | 381 of 388 (98%) |
| `@octokit/plugin-rest-endpoint-methods` 18.0.0 (what `octokit.rest.*` uses) | a ready table, `dist-src/generated/endpoints.js`: `repos: { get: ["GET /repos/{owner}/{repo}"] }` | 1051 | 1000 (95%) | 962 of 1281 (75%) |

Samples: `stripe.customers.create` → `POST /v1/customers`; `openai.chat.completions.create` → `POST /chat/completions`; `openai.responses.create` → `POST /responses`; `octokit.rest.repos.get` → `GET /repos/{owner}/{repo}`.

## The misses

- **Stripe:** `oauth.token` (`POST /oauth/token`) is on `connect.stripe.com` and not in the API spec. The 65 spec operations the SDK does not reach are mostly preview or internal.
- **OpenAI:** a handful of list-style methods use a generic pager whose HTTP method the first-pass script read wrongly (for example `vectorStores.search` is a POST). A real generator has to read the method option passed to the pager.
- **Octokit:** the 51 misses are GitHub Enterprise and Copilot endpoints that are not in the `api.github.com` 2026-03-10 spec we watch. That is expected, not an error.

## What this means for the generator

- One small extractor per SDK, run when the SDK version changes, writing a versioned table (SDK name and version recorded in it).
- Matching path parameters by position (`/v1/customers/${id}` equals `/v1/customers/{customer}`), as the spec diff already does.
- The generated table is checked against the vendor spec it should match. Anything that does not match is listed for review, not silently dropped.
- The research script used for this note was a one-off and is not kept. The real generator gets its own tests.

## Not checked

- Older major versions of the SDKs that customers' repos may pin (for example `stripe` v14). Tables for older versions may be needed, since a repo uses the version in its lockfile.
- Python, Java and Go SDKs (TypeScript first, `0026`).
