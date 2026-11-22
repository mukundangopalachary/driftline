# Changelog extraction (LLM)

> Status: built 2026-11-22 (`collector/src/driftline_collector/{changelog,llm,extract,review}.py`). Follows `decisions/0021`. Details below not set by 0021 are **Claude's choices**, owner can change them.

## Flow

1. A Markdown changelog source has a new version. It is split into entries: a top-level list item with its indented lines, under the nearest heading. A section with no list items is one entry. Entries are identified by heading plus text with whitespace collapsed, so re-wrapping or moving an entry does not make it new.
2. Only **new** entries go to the model, one call per entry. The first version of a source is the baseline, so old entries are never sent.
3. The model returns structured changes (type, summary, verbatim quote, endpoints, field, date, API version, confidence). Severity is set by code.
4. Each change is accepted automatically only with confidence ≥ 0.80 (0.90 for breaking) **and** all checks passing (quote found word for word in the entry, ignoring whitespace and `*` emphasis; required fields valid; every named endpoint present in the newest snapshot of the vendor's specs, ignoring path-parameter names). Otherwise `pending_review`, with the reasons in `review_note` (`held: ...`).
5. Snapshot, `llm_extractions` rows and changes are stored in one transaction. One row per endpoint (`0022`). Changelog changes have no `from_snapshot_id`. Their dedup key is built from the entry, so an entry seen again later is not stored twice.

Nothing is dropped automatically:

- An answer that does not parse becomes one held `docs_only` placeholder carrying the entry text, linked to an `llm_extractions` row with `parsed_ok = false`.
- A failed call (network, quota, server) stores nothing and fails the check. The next check tries again, and answers already received come from the cache.
- With no `GEMINI_API_KEY`, new entries fail the check ("N new entries but no LLM configured") rather than being skipped, because storing the snapshot would make them the base of the next comparison.

## Model and limits

- **Model: `gemini-2.5-flash`**, pinned (setting `LLM_MODEL`). Picked by Claude for availability when the owner asked for a high-availability model. On 2026-11-22, `gemini-3.8-flash` returned `503 high demand` and the SDK's retries took about 3 minutes. A `-latest` alias was avoided because it would change answers under the same cache key.
- **Free-tier limits seen on 2026-11-22**, from 429 responses, not from docs: **5 requests per minute** and **20 requests per day** for `gemini-2.5-flash`. Calls are spaced 13 s apart (`LLM_MIN_INTERVAL_SECONDS`). Each call has a 90 s timeout and at most 2 attempts.
- What 20 a day means: fine for normal running, since GitHub's breaking-changes log changes a few times a year and only new entries are sent. Not enough to replay a whole changelog in one day.

## Cache

As in `0021`: Redis key `llm:v1:<sha256>` over model, prompt version, settings and normalised input, with a 7-day TTL. Only usable answers are cached. The cache fails open. On a cache hit the existing `llm_extractions` row is reused. If none was committed (because the earlier check failed), the cached answer gets its own row.

## Review

`python -m driftline_collector review` goes through held changes interactively: accept, reject, accept with a corrected type, or skip. The rows of one extracted change are reviewed together. `review --list`, `review --accept ID [--type T] [--note N]` and `review --reject ID [--note N]` do the same without prompts. Severity is recomputed when the type is corrected. The reviewer's note is appended to the hold reasons. After each run the collector logs how many changes are waiting.

## Checked against real data (2026-11-22)

`extract` on GitHub's `CHANGELOG.md`, section "Version 2026-03-10", 36 entries answered before the daily quota ran out:

- The plan's replay case came out right: `rate` removed from `GET /rate_limit` (breaking), `permission` removed from team creation (breaking), the submodule `type` change (breaking), `use_squash_pr_title_as_default` removed (breaking).
- Deprecations were typed as deprecations. Status-code changes (403 to 451) were typed as breaking.
- About 3 s per entry, with one outlier at 44 s.
- **Confidence was 1.00 on almost every item.** The model's self-reported confidence gives little signal, which `0021` expected. In practice the checks (verbatim quote, endpoints in the spec) do the filtering. No evaluation set exists yet to measure precision.

Not run live: the endpoint check against the stored GitHub spec in a full `run` (no new changelog entries since the baseline). It is covered by tests.
