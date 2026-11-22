# 0020: Source registry is a YAML file in the repo

- Date: 2026-11-22
- Decided by: owner ("we can go for yaml")
- Status: accepted

## Decision

The Stage 2 source registry is a YAML file in the repo, `collector/sources.yml`. It lists, per vendor, where the collector looks. Changes go through git review and need a deploy.

Runtime state does not live in the file. ETag, last content hash or commit, last success time and failure count go in a Postgres table the collector writes (`0019`), because a file in git cannot hold changing state and source breakage (404, format change) has to be detected.

## Example (illustrative draft, not final)

Claude's sketch of the shape. Field names, intervals and the `watch` values are proposals, and the real file is written when the collector is built. URLs and facts come from `docs/research/vendor-sources.md`.

```yaml
# collector/sources.yml
# `vendor` must match a slug in the vendors table (api migrations own that table).
version: 1

vendors:
  - vendor: github
    sources:
      - id: github-rest-2026-03-10
        kind: openapi_spec
        api_version: "2026-03-10"          # matches the version a user declares
        url: https://raw.githubusercontent.com/github/rest-api-description/main/descriptions/api.github.com/api.github.com.2026-03-10.json
        format: json
        watch: etag                         # raw GitHub URLs answer If-None-Match with 304
        poll_interval: 6h
      - id: github-rest-breaking-changes
        kind: changelog_markdown            # human-written breaking-changes log, quoted as source text
        url: https://raw.githubusercontent.com/github/rest-api-description/main/descriptions/api.github.com/CHANGELOG.md
        format: markdown
        watch: etag
        poll_interval: 6h

  - vendor: stripe
    sources:
      - id: stripe-latest
        kind: openapi_spec
        api_version: null                   # one file covers all versions
        url: https://raw.githubusercontent.com/stripe/openapi/master/latest/openapi.spec3.json
        format: json
        watch: etag                         # release tags can hold an identical spec, so never watch tags
        poll_interval: 6h

  - vendor: openai
    sources:
      - id: openai-openapi
        kind: openapi_spec
        api_version: null
        url: https://raw.githubusercontent.com/openai/openai-openapi/main/openapi.json
        format: json
        watch: etag
        poll_interval: 1h                   # commits several times a day
        ignore:                             # cosmetic noise to drop before classifying (to be defined)
          - description_only
          - enum_to_const
```

## Not decided here

- The exact schema of the file, and validating it (for example with a JSON Schema) when the collector starts.
- Poll intervals, which are placeholders.
- Whether `ignore` rules live in the YAML or in code.
- The state table's columns.
- Which GitHub spec versions to list (each API version, or only the newest), and whether Stripe's `preview/` spec is in scope (still open in `0018`).
