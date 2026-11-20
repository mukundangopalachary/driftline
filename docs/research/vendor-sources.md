# Vendor change sources (Stage 2 input)

> Checked 2026-11-20 for the 8 seeded vendors (`decisions/0016`). The summary table comes from web search. The "Hands-on check" section below was done by calling the GitHub API and the raw spec URLs and diffing real spec versions. Nothing here is decided: the first 3 vendors are the owner's pick.

## Summary

| Vendor | Public OpenAPI spec found | Change feed found | Notes |
|---|---|---|---|
| Stripe | Yes: `github.com/stripe/openapi` (`/latest/` v1 and v2, `/preview/`) | Commits on the repo, plus the docs changelog | OpenAPI 2.0 files deprecated. Release tags do not reliably signal a spec change, see below. |
| GitHub | Yes: `github/rest-api-description` (3.0 and 3.1, bundled and dereferenced, one file per API version) | A breaking-changes `CHANGELOG.md` per API version in the repo, plus the GitHub blog changelog RSS | Official. Some headers and multi-segment path params not described. |
| OpenAI | Yes: `openai/openai-openapi`, OpenAPI 3.1, `openapi.yaml` and `openapi.json` | `platform.openai.com/docs/changelog` (HTML page, content not inspected) | Mirror, "do not send PRs". A fork says the newest spec may live on a Stainless-hosted file or a `manual_spec` branch. Which is authoritative is unclear. |
| Twilio | Yes: `twilio/twilio-oai` (60 JSON files, one per API) | Spec repo releases, plus `twilio.com/en-us/changelog` (HTML) | Helper-library changelogs exist but are not the API changelog. |
| SendGrid | Yes, in beta: `twilio/sendgrid-oai`, OpenAPI v3.1 | `CHANGELOG.md` in that repo. `docs.sendgrid.com/changelog` returns 404 | `sendgrid/sendgrid-oai` now returns 404 from the GitHub API, so use `twilio/sendgrid-oai` (active, last spec commit 2026-11-10). Beta may not cover every feature. |
| Anthropic | **Not found.** Search sources disagreed. The official SDK's `.stats.yml` holds no spec URL (only an endpoint count), and no `anthropics/anthropic-openapi` repo exists | Yes: release notes at `platform.claude.com/docs/en/release-notes/overview` (also served as markdown) | Treat as changelog-only until a spec is found. |
| Slack | Yes but **stale**: `slackapi/slack-api-specs`, OpenAPI 2.0, archived, last commit 2021-09-07 | Yes: `docs.slack.dev/changelog` and an RSS feed | Do not use the spec. Changelog only. |
| Shopify | **Not found.** No OpenAPI file for the Admin API turned up | Yes: RSS feed at `shopify.dev/changelog/feed.xml`, entries tagged by API (checked, 200, updates within the hour) | Admin GraphQL is the main API and REST is legacy. A GraphQL schema is a different kind of source than an OpenAPI file and would need its own diff approach. Not checked. |

## Hands-on check (2026-11-20)

**Freshness** (GitHub API, repo level)

| Repo | Archived | Last spec change | Licence (repo) |
|---|---|---|---|
| stripe/openapi | no | 2026-11-20, about monthly for the GA spec | MIT |
| github/rest-api-description | no | 2026-11-17, several per week | MIT |
| openai/openai-openapi | no | 2026-11-20, several per day | MIT |
| twilio/twilio-oai | no | 2026-11-17 (releases 2026-10-12, 11-05, 11-17) | MIT |
| twilio/sendgrid-oai | no | 2026-11-10 (previous 2026-10-28) | MIT |
| slackapi/slack-api-specs | **yes** | **2021-09-07** | MIT |

Licences are the repo licence from the GitHub API, not a reading of the terms of each spec file.

**Files**
- Stripe `latest/openapi.spec3.json`: 5.2 MB (the `.sdk` variants are 9 MB, YAML 8 and 14 MB). One file for everything.
- GitHub: one file per API version (`api.github.com.2022-11-28.json`, `...2026-03-10.json`, about 14 MB each), plus an unversioned "current" file. This lines up with the version a user declares.
- OpenAI `openapi.json` 5.1 MB, `openapi.yaml` 4.3 MB.
- Twilio: 60 files, one per API, e.g. `twilio_api_v2010.json` 1.9 MB.
- SendGrid: `spec/json` and `spec/yaml` in `twilio/sendgrid-oai`.

**Conditional requests.** Raw GitHub URLs for Stripe, GitHub, OpenAI, Twilio and SendGrid return an `ETag` and answer `If-None-Match` with 304. Slack's changelog page does too. The Claude release-notes page and the Shopify feed send **no ETag or Last-Modified**, so those need a content hash to detect change. Request-rate limits on raw URLs were not tested. Unauthenticated `api.github.com` is limited (60 requests per hour is the documented figure, not tested here).

**Diff size between real consecutive versions** (spec JSON parsed, keys sorted, line diff, so it measures change volume, not meaning):

| Spec | Pair | Paths | Schemas | Changed lines |
|---|---|---|---|---|
| Stripe latest | 2026-09-25 to 09-30 | 454, none added | 1701 | 61 |
| Stripe latest | 09-30 to 10-29 | +47 | +228, -1 | 44,321 |
| Stripe latest | 10-29 to 11-19 | +3 | +59 | 6,944 |
| GitHub 2026-03-10 | 11-16 to 11-17 | 842, 11 changed | +1 | 132 |
| OpenAI | four commits on 2026-11-20 | 245, none added | 2291 | 35, 2, 2 |
| Twilio api_v2010 | 09-28 to 10-06 to 11-05 | 121, 1 and 2 changed | 150 | 2, 16 |

Reading: OpenAI and Twilio changes are tiny per commit, and many OpenAI ones are description wording or enum-to-const rewrites, which is the cosmetic noise Stage 2 warns about. Stripe changes arrive in monthly batches and can be large. GitHub changes are frequent and small.

**Two findings that matter for the design**
- Stripe's release tags (v2600, v2601, v2602) contain a byte-identical `latest/openapi.spec3.json`. A tag is not a reliable "the spec changed" signal. Commits touching the file are.
- GitHub's repo carries a human-written breaking-changes log per API version (`descriptions/api.github.com/CHANGELOG.md`, 28 KB, starts "REST API Breaking Changes for GitHub Free, Pro & Team", with entries per version such as 2026-03-10). That is quoted source text for breaking changes and a ready test for "replay a known historical breaking change".

**Still not checked**
- Request-rate limits on raw URLs and on the docs pages.
- OpenAI's, Stripe's and Twilio's changelog pages beyond HTTP 200 (what they contain, whether scrapable).
- Whether Stripe's `latest` monthly batches hide breaking changes inside large diffs (only line counts were measured).
- The licence terms of the spec files themselves.

## What this means for the Stage 2 pick

Best evidence for spec diffing: **GitHub** (versioned files plus its own breaking-changes log), **Stripe** (active, large monthly batches, release tags unreliable), **OpenAI** (very active, noisy), **Twilio** (active, small diffs, many files). SendGrid works but is beta. **Slack's spec is unusable** (stale since 2021), so Slack is changelog-only. **Anthropic** and **Shopify** have no spec found and would test the changelog path (RSS for Shopify, markdown page for Anthropic). This is input for the owner, not a choice.

## Sources

- https://github.com/stripe/openapi
- https://docs.github.com/en/rest/about-the-rest-api/about-the-openapi-description-for-the-rest-api
- https://raw.githubusercontent.com/openai/openai-openapi/main/README.md
- https://github.com/twilio/twilio-oai
- https://github.com/sendgrid/sendgrid-oai/blob/main/README.md
- https://platform.claude.com/docs/en/release-notes/overview
- https://github.com/slackapi/slack-api-specs and https://docs.slack.dev/changelog/
- https://shopify.dev/changelog and https://shopify.dev/changelog/feed.xml
- GitHub REST API (`api.github.com/repos/...`) and the raw URLs above, called 2026-11-20
- https://raw.githubusercontent.com/github/rest-api-description/main/descriptions/api.github.com/CHANGELOG.md
