# Vendor change sources (Stage 2 input)

> Checked 2026-11-20 by web search for the 8 seeded vendors (`decisions/0016`). These come from search results and snippets. **No spec file was downloaded or opened**, so format, size, freshness and licence still need a hands-on check before building on any of them. Nothing here is decided: the first 3 vendors are the owner's pick.

## Summary

| Vendor | Public OpenAPI spec found | Change feed found | Notes |
|---|---|---|---|
| Stripe | Yes: `github.com/stripe/openapi` (`/latest/` v1 and v2, `/preview/`) | GitHub releases of that repo, plus the docs changelog | OpenAPI 2.0 files deprecated. Old versions kept as tags. Strongest evidence. |
| GitHub | Yes: `github/rest-api-description` (3.0 and 3.1, bundled and dereferenced, per product) | Not checked (GitHub changelog page not searched) | Official. Some headers and multi-segment path params not described. |
| OpenAI | Yes: `openai/openai-openapi`, OpenAPI 3.1, `openapi.yaml` | Not checked | Mirror, "do not send PRs". A fork says the newest spec may live on a Stainless-hosted file or a `manual_spec` branch. Which is authoritative is unclear. |
| Twilio | Yes: `twilio/twilio-oai` (`json/` and `yaml/`) | Spec repo releases. The API changelog page was not found | Helper-library changelogs exist but are not the API changelog. |
| SendGrid | Partly: `sendgrid-oai`, OpenAPI v3.1 file in beta, older Swagger 2 and v3 files | CHANGELOG file in the repo (contents not read) | The `sendgrid/sendgrid-oai` repo was archived 2024-07-15. A go.dev page points to `twilio/sendgrid-oai` as the newer home. Beta may not cover every feature. |
| Anthropic | **Unclear.** Sources disagree: one catalog says none is published, another links a spec hosted on cloud storage under a Stainless path | Yes: release notes at `platform.claude.com/docs/en/release-notes/overview` | The storage file could not be opened. Do not rely on it until checked. |
| Slack | Yes but weak: `slackapi/slack-api-specs`, OpenAPI 2.0, **archived and read-only** | Yes: developer changelog at `docs.slack.dev/changelog` | The spec may be stale since the repo is archived. |
| Shopify | **Not found.** Search surfaced no OpenAPI file for the Admin API | Yes: developer changelog with an RSS feed (`shopify.dev/changelog/feed.xml`), entries tagged by API | Admin GraphQL is the main API and REST is legacy. A GraphQL schema is a different kind of source than an OpenAPI file and would need its own diff approach. Not checked. |

## What this means for the Stage 2 pick

By evidence strength for spec diffing, the best candidates are the ones with an official repo that is still active: **Stripe, GitHub, OpenAI, Twilio**. Anthropic and Shopify have good changelogs but unconfirmed or missing specs, so they would exercise the changelog (LLM extraction) path rather than the spec-diff path. Slack and SendGrid have spec repos with archive and beta caveats. This is input for the owner, not a choice.

## Not checked

- Whether each spec repo is actively updated (last commit dates), and how often it changes.
- Spec size and whether diffs between versions are readable and low-noise.
- Licence terms for each spec (only OpenAI's MIT was mentioned, second-hand).
- GitHub's and OpenAI's changelog pages as sources.
- Rate limits and conditional-request support (ETag) on the raw spec URLs.

## Sources

- https://github.com/stripe/openapi
- https://docs.github.com/en/rest/about-the-rest-api/about-the-openapi-description-for-the-rest-api
- https://raw.githubusercontent.com/openai/openai-openapi/main/README.md
- https://github.com/twilio/twilio-oai
- https://github.com/sendgrid/sendgrid-oai/blob/main/README.md
- https://platform.claude.com/docs/en/release-notes/overview
- https://github.com/slackapi/slack-api-specs and https://docs.slack.dev/changelog/
- https://shopify.dev/changelog
