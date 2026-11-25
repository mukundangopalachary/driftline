# 0034: Runtime collection (Stage 6): client library, project API keys, retention, Kafka

- Date: 2026-11-25
- Decided by: owner for the method ("option A") and for one API key per project. Retention and rollup windows, and the Kafka question, were handed to Claude ("lets have retention and rollup windows, for 3 take the best decision"). Those are marked **Claude's choice**; the owner can change them.
- Status: accepted, not built

## Decision

1. **Method: a small client library inside the customer's app** (owner). TypeScript first, since the scanner reads TypeScript only. Log ingestion and a proxy were considered and not chosen: logs carry too much that Driftline does not want, a proxy puts Driftline on the customer's request path.
2. **One API key per project** (owner). The library sends batches with it. Keys are shown once, stored as a SHA-256 hash (they are long random values, so no slow hash is needed), show a short prefix in the UI, and can be revoked. A key reveals only its own project. Rotating means creating a second key, then revoking the first.

## What leaves the customer's process (Claude's choice, the PII posture)

Metadata only. The library aggregates in memory and flushes **one batch per minute**. A batch is a list of counters, each keyed by: vendor slug, HTTP method, path, status class (2xx, 4xx and so on), and API version if the vendor sends it. Each counter has a call count. A batch also has a random `batch_id` and the window start time.

- **Path:** query string and fragment dropped. Any segment that contains a digit or is 20 or more characters becomes `:id`, except version segments like `v1`. So `/v1/customers/cus_Nq81x` is sent as `/v1/customers/:id`. The server matches paths to the vendors' spec templates as for scans (`0030`).
- **Response headers:** only `Deprecation` and `Sunset`, each cut to 100 characters, kept with the counter they were seen on.
- **Never sent:** request or response bodies, any other header, hostnames (vendor is resolved from a list inside the library), tokens, IPs.
- The ingest endpoint rejects unknown fields rather than storing them (same allowlist idea as the audit trail, `0033`).
- Library failures must never affect the host app: sending is asynchronous, bounded in memory, and errors are swallowed and counted. If the process dies, up to one unflushed minute is lost.

## Path through the system (Claude's choice)

`library --HTTPS batch + key--> API ingest endpoint --> Kafka topic --> aggregator --> Postgres`

- The **API** hosts the ingest endpoint because it already owns keys, the database and rate limiting. It checks the key, validates against the allowlist, rate limits per key, and produces to Kafka. It does no aggregation.
- The **aggregator** (separate Java service, as already decided) consumes and rolls up.
- **Kafka stays** (the owner's stack decision), single broker in Compose, one topic partitioned by project id. Reasons: it decouples ingestion from the aggregator so the aggregator can restart without losing batches, and its retention gives a replay window. A simpler design (aggregator reading a Postgres table, or RabbitMQ) would work at beta volume. It would remove Kafka as a thing to run. Keeping Kafka costs one more always-on service on the free-tier hosting of `0032`, which is unresolved: **check that a managed Kafka or a small self-run broker fits before deploying Stage 6.** If it does not fit, falling back to RabbitMQ with the same event shape is the cheapest change.
- **Exactly-once effect:** delivery is at least once at every hop. The aggregator commits the Kafka offset only after its Postgres transaction commits, and stores each `batch_id` (unique) so a redelivered batch changes nothing. Documented limits: up to one unflushed minute lost when a customer's process dies; a batch older than the `batch_id` retention (7 days) that is redelivered would be counted twice.

## Retention and rollup windows (Claude's choice)

| Data | Kept | Why |
|---|---|---|
| Kafka topic | 7 days | Replay window after an aggregator bug or outage. Also bounds double counting |
| Processed `batch_id`s | 7 days | Same window as the topic |
| Hourly rollups per project, vendor, method, path template, API version | 30 days | Shows recent traffic and trends, matches the 30-day scan retention (`0031`) |
| Daily rollups of the same | 13 months | Year-over-year deprecation planning at small size |
| `last_seen`, first seen, and latest `Deprecation` and `Sunset` per endpoint | while the project exists, endpoint dropped after 13 months unseen | The alert label "seen in traffic" needs it |

Hourly rows are summed into daily rows then deleted by a daily job in the aggregator. Deleting a project, or revoking and deleting its data, removes its rollups at once. No separate time-series store: Postgres holds these tables, and a measured problem is needed before that changes (stack rule).

## Consequences

- A fourth always-on service (aggregator) and possibly a broker in deployment.
- Customers must add a dependency to their app. This is the heaviest trust ask in the plan; the library's code and its fixed field list are the answer to "what does it send".
- Usage shown from runtime is by path template and may miss calls made outside the library's patched client.

## Built (2026-11-25)

- API: migrations V13 (keys) and V14 (rollups), key create, list and revoke, `POST /api/ingest/v1/batches` (strict shape, server-side cleaning, 120 batches a minute per key, 503 when Kafka is down), `KafkaBatchPublisher`. Aggregator service `aggregator/`. Kafka (KRaft, one node) in Compose.
- Library: `clients/typescript/` (package name `@driftline/runtime`, not published, **both are Claude's placeholders**). Wraps global `fetch`, recognises the four vendors by hostname, sends one batch a minute, resends the same batch id after a 5xx or 429, drops a batch the server refuses for good, never throws into the app, timer does not keep the process alive.
- **Path rule, refined after a test failed:** version segments are `v1`, `v1beta`, `v1alpha`; a trailing `:action` word is kept, so Gemini's `models/gemini-2.5-flash:generateContent` becomes `models/:id:generateContent` and still matches the spec's template. The same rule is in the library and the server.
- **Not built:** publishing to npm, a run with one real application (the exit criterion). Only global `fetch` is patched: SDKs that bring their own HTTP client (the Stripe and Octokit SDKs on some versions) will not be seen until a later step.

## Not decided here

- Package name, distribution (npm), and which HTTP clients the first version patches (global `fetch` first is my suggestion).
- How "seen in traffic" changes alert ranking and wording (a later step, `0030` already labels `declared` and `code`).
- Which vendors' calls the library recognises (the four covered vendors first).

## Addendum (2026-11-25, owner): every project has a key, and any future SDK uses it

- **Every project gets an API key.** The project key is the only credential for runtime ingest. The project page has an API keys panel: create (full key shown once), list (prefix, created, last used), revoke. A key cannot be shown again after creation because only its hash is stored; a lost key is replaced by creating a new one and revoking the old.
- **Any SDK Driftline builds later authenticates with the same project key** against `POST /api/ingest/v1/batches`, so the key format and ingest contract are a public interface: change them only with a versioned path (`/v1/`).
- **Built:** creating a project also creates a key named `default`. It is returned once in the create response (`apiKey`), and the web app opens the project page with it shown once.

## Addendum (2026-11-25): runtime data in the dashboard and alerts

- **Seen in traffic (alert label `traffic`, the strongest of declared < code < traffic).** The matcher alerts when a change touches an endpoint the project's app was seen calling in the last 30 days, even without a declaration. Method must match unless the spec does not say; paths compare with parameters by position (`:id` from the library equals `{name}` in a spec), with or without a leading version segment (OpenAI's spec has no `/v1`); the runtime API version must be empty, or equal the change's, or the change must have none. Only changes known after the endpoint was first seen count, like declarations.
- **Live call counts.** The alert list counts calls to the changed endpoints from the last 30 days (`runtime_hourly`) on every read, so a label set at match time is not the only signal. The dashboard shows "seen in your traffic: N calls in 30 days" on a group and per endpoint for premium.
- **Runtime usage panel.** `GET /api/projects/{id}/runtime-usage`: endpoints seen in 30 days with calls, errors (4xx and 5xx), last seen and the vendor's `Deprecation`/`Sunset` values, at most 200, most called first.
- **Not verified:** path matching against real vendor specs. Tests use made-up paths; Stripe, OpenAI, GitHub and Gemini spec paths against what the library really sends should be checked in the exit-criterion run.

## Addendum (2026-11-25): paths are spec paths, found by checking the rule against the real specs

Checking the path rule against the four specs in the dev database found three flaws in "a digit or 20+ characters means id": static segments such as Stripe's `balance_transactions` and `financial_connections` (20+ characters) and GitHub's `users-1-day` were turned into `:id`; GitHub's `{owner}` and `{repo}` (no digits) were kept, which would have sent private repository names; and Stripe ids without a digit (about 8% of random ones) were kept.

- **The library now sends the vendor's spec path.** The app's request path is matched against the vendor's spec paths (generated into `clients/typescript/src/templates.ts` by `scripts/generate-path-templates.py`, which reads the newest snapshots in the dev database). `:id` matches any one segment, the most specific path wins, and a leading version segment may be missing from the spec (OpenAI). A test builds a request from every spec path (about 1,650) and checks the values never appear in what is sent.
- **A path the specs do not have** keeps only segments that appear in that vendor's specs, all others become `:id`. A name only the app knows is dropped, unless it equals a word the vendor uses (GitHub has an `/octocat` endpoint, so an owner named `octocat` would show).
- **The API keeps a known spec path as sent** (`runtime-paths.json`, written by the same script) and applies the older id-stripping rule to anything else. Run the script again when specs change (new endpoints would otherwise be stripped by the older rule).
- Not verified against a real app: whether Stripe's Node SDK with `Stripe.createFetchHttpClient()` and the Octokit, OpenAI and Gemini SDKs really go through the global `fetch` (from memory, not tested here). `clients/typescript/README.md` says how to use the library; the package stays `"private": true` and its name is still a placeholder.
