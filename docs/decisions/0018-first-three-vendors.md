# 0018: First 3 monitored vendors

- Date: 2026-11-20
- Decided by: owner
- Status: accepted

## Decision

Stage 2 starts with **GitHub, Stripe and OpenAI**. All three publish an official OpenAPI spec in an active GitHub repo, so the first collector proves the deterministic spec-diff path.

Evidence for each is in `docs/research/vendor-sources.md` (checked 2026-11-20):

| Vendor | Spec source | Notes for the collector |
|---|---|---|
| GitHub | `github/rest-api-description`, one file per API version (e.g. `api.github.com.2026-03-10.json`, about 14 MB), plus `descriptions/api.github.com/CHANGELOG.md` listing breaking changes per version | Small, frequent changes. The CHANGELOG is quoted source text and a ready test for replaying a known breaking change |
| Stripe | `stripe/openapi`, `latest/openapi.spec3.json` (5 MB, v1 and v2 in one file) | Monthly batches, up to tens of thousands of changed lines. Release tags can hold an identical spec, so watch commits to the file, not tags |
| OpenAI | `openai/openai-openapi`, `openapi.json` (5 MB) or `openapi.yaml` | Very frequent commits, many are wording or enum-to-const rewrites. Needs noise filtering. A fork says the newest spec may be hosted elsewhere, authoritative source not confirmed |

## Consequences

- The first 3 exercise spec diffing only. The changelog path (LLM extraction, Anthropic, Shopify, Slack) is not exercised yet, so the LLM provider decision can wait.
- The `vendors` rows already exist (V3). Version rules already exist for all three (V4).

## Not decided here

- The source registry format and where it lives.
- How the collector writes to the Java side.
- LLM provider and where its output is stored.
- How to cut cosmetic noise (description-only changes, enum-to-const) from classification.
- Which GitHub spec file(s) to watch (each API version, or only the newest), and whether Stripe's `preview/` spec is in scope.
