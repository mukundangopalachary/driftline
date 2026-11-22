# Spec diff

> Status: built 2026-11-22 (`collector/src/driftline_collector/specdiff.py`). The rules and noise rules below are **Claude's choices**, made under the owner's "u decide the rest" for the collector. The owner can change any of them.

## What it does

When an OpenAPI source has a new version, the collector compares it with the previous snapshot before storing anything. Each difference becomes one `api_changes` row with one `api_change_endpoints` row (method, path, field), as decided in `0022`. Snapshot and changes are written in one transaction. If the diff fails, nothing is stored, the source counts as `failing`, and the same version is diffed again on the next check.

The first snapshot of a source is the baseline and produces no changes.

## Rules

A change is breaking when the API now **accepts less** in a request, or can **return more** (other types, null) in a response, than client code was written against.

| What changed | Request side | Response side |
|---|---|---|
| Endpoint removed | breaking | |
| Endpoint added | additive | |
| Field or parameter removed | breaking | breaking |
| Field or parameter added | breaking if required, else additive | additive |
| Optional field becomes required | breaking | ignored |
| Type no longer accepted, or new type returned | breaking | breaking |
| No longer accepts null, or can now be null | breaking | breaking |
| Allowed values removed | breaking | ignored |
| Allowed values added | additive | additive |
| Marked deprecated | deprecation | deprecation |
| Success status code replaced (no 2xx code kept) | | breaking |

Deprecation markers read from the specs (checked in the real files, 2026-11-22):

- `deprecated: true` on operations, parameters and schemas (all three vendors).
- GitHub `x-github.removalDate` on deprecated operations. Used as `effective_date`.
- OpenAI `x-openai-enum-deprecations`, per enum value, with a message like "Announced shutdown date: 2026-12-11". The date is read from the message.

Severity comes from `collector-schema.md` (`severity.py`). Spec-diff changes are stored `accepted`.

## Noise rules

Vendor specs change wording much more often than behaviour (`research/vendor-sources.md`). Never compared: descriptions, summaries, titles, examples, `format`, `x-*` extensions (except the deprecation markers above). Also treated as equal:

- key order and list order;
- `enum: [x]` and `const: x`;
- `nullable: true`, `type: [..., "null"]`, `anyOf: [X, {type: null}]`, and `null` inside an enum;
- renamed path parameters (`/a/{id}` and `/a/{customer}` are the same endpoint).

So wording-only edits produce **no change at all**. `docs_only` changes come from changelogs (the LLM step), not from specs.

**One edit, one row per endpoint.** A schema reused at many depths is reported once per endpoint, at its shortest field path. Without this, Stripe's nested expandable objects turned one month's batch into 719,335 rows.

## Evidence stored

- `source_quote`: the changed fragment as JSON, for example `"rate": {"$ref": "#/components/schemas/rate-limit"}`. Cut at 1000 characters with `quote_truncated` set.
- `source_url`: the spec URL plus a JSON pointer to the fragment. For removals the pointer is into the older version (`from_snapshot_id`), because the fragment is gone from the current file.

## Checked against real data (2026-11-22)

| Case | Result |
|---|---|
| GitHub `2022-11-28` to `2026-03-10` (replay of the published breaking changes) | 826 breaking, 0 other. Includes `GET /rate_limit` response field `rate` removed, `POST /orgs/{org}/teams` request field `permission` removed, and `use_squash_pr_title_as_default` removed across repo endpoints, all matching GitHub's `CHANGELOG.md` |
| 3 OpenAI commits titled "Replace enum with const" or similar | 0 changes each |
| OpenAI commit "Add session budget controls" | 14 additive (new `spend_control` field, new status `budget_reached`) |
| Stripe `2026-09-30` to `2026-10-28` | 5,496 additive |
| Stripe `2026-10-28` to `2026-11-18` | 2,225 additive, from 70 distinct spec edits touching 288 endpoints. Diff, compress and store took 2.7 s |

The diff of two GitHub files (14 MB each) took 0.3 s, with about 170 MB of memory for both parsed files.

## Open (owner)

- **Stripe fan-out.** Most of Stripe's rows reach an endpoint only through expandable fields (objects returned only when the client asks with `expand[]`). For example, a field added to `refund` shows up on 201 endpoints. That is correct at the per-endpoint level `0022` calls for, but it is a lot of low-severity rows. Options when this matters: leave it (the free tier groups by type anyway), skip paths that go through an expandable field, or cap the depth. Not changed until the owner decides.
- **Response enum additions** are stored as additive, `low`. Clients that switch over every value could break on a new one. Left as additive to keep noise down.
