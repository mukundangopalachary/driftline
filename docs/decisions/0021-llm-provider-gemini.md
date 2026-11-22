# 0021: LLM provider is the Google Gemini API

- Date: 2026-11-22
- Decided by: owner ("google gemini api, i dont have claude's api keys")
- Status: accepted

## Decision

The collector's LLM extraction step uses the Google Gemini API. The owner has no Anthropic API keys, which settled it. Options considered: Anthropic, OpenAI, Gemini, a self-hosted open model, a provider-agnostic wrapper.

## What the LLM does (unchanged)

It is called only for unstructured changelog text the collector already fetched (`plan.md` Stage 2). It returns the structured change fields. It does not browse, pick sources or know about projects. The first 3 vendors (`0018`) have OpenAPI specs and do not need it yet.

## Consequences (Claude's notes, not owner decisions)

- A Google API key goes in the git-ignored `.env`, like the other secrets. Not added yet, because no collector code exists.
- The input is public vendor text, not customer data, so the provider's data handling matters little here. That changes for any later feature that sends customer code.
- Current Gemini model names, prices, limits and structured-output support were **not verified**. Check them against Google's docs when this is built.
- Quality on changelog extraction is untested. The plan's evaluation set (real changelogs with expected output) is how to check it.

## Decided later, 2026-11-22 (owner)

- **Model tier:** the faster model for now, moving to the more accurate one later. (Owner wrote "faster one for now, lets go for accurate". Read as: faster now, accurate later. Owner to correct if meant otherwise.) The specific Gemini model is still to be picked against Google's current docs.
- **Thin wrapper:** the collector calls the LLM through its own small interface, so the provider and model are loosely coupled and swappable by config.
- **Response cache:** cache LLM responses, so identical input text is not sent twice.
- **Vector search for similar items:** the owner wants a vector store for similarity search. See the conflict note below. Store and purpose still open.

### Conflict to resolve: vector store vs "no further datastore"

`CLAUDE.md` and `architecture.md` say Postgres is the system of record and no further datastore is added until a measured problem needs one (Redis is the single exception, limited to token state by `0012`). A separate vector database would be a new datastore, and a response cache in Redis would widen `0012`. Options the owner can pick from:

- `pgvector`, a Postgres extension: vectors live in Postgres, no new service. Needs a Postgres image with the extension.
- A separate vector database: a new service, which amends the "no further datastore" rule.
- Response cache as a Postgres table keyed by a hash of the input text, model id and prompt version. The raw outputs are stored anyway, so the table can double as the cache.

Also open: what the similarity search is for (for example spotting the same change reported by two sources, or matching a changelog entry to a spec diff), and which embedding model makes the vectors.

## Resolved later, 2026-11-22 (owner)

- **No vector store for now.** Claude's assessment, given when asked: not needed yet. The first 3 vendors use no LLM at all, volume is low, and the likely similarity uses (the same change reported by two sources, a changelog entry matching a spec diff) can start with deterministic matching on vendor, version, endpoint and change type. Revisit if fuzzy cross-source matching turns out to be needed. The "no further datastore" rule stays intact.
- **LLM responses are cached in Redis.** This widens Redis's scope, recorded in `0012`.

## Claude's choice (delegated by owner): confidence threshold

- An LLM-extracted change is **accepted automatically only if** the model's confidence is **0.80 or higher** and all checks pass:
  1. the quoted source text appears word for word in the fetched source,
  2. required fields are present and valid (type, severity, quote, source URL),
  3. when the vendor has a spec, any named endpoint exists in it.
- Anything else is **held for manual review**. Nothing is discarded automatically.
- **Breaking changes need 0.90** to be accepted automatically, because a false breaking alert costs the most trust.
- Reasoning: a model's self-reported confidence is poorly calibrated, so the checks carry as much weight as the number. Revisit both thresholds once the evaluation set gives real precision figures.

## Claude's choices (delegated by owner, 2026-11-22): cache and review

### Cache key and lifetime

- Key: `llm:v1:<sha256>` where the hash covers the model id, the prompt version, the generation settings (temperature and the like) and the input text after normalising line endings and trailing whitespace. Changing the model, the prompt or the settings gives a new key, so stale answers are never reused. `v1` is bumped if the key format itself changes.
- Value: the model's response as JSON.
- Lifetime: **7 days.** The owner suggested a day or two. Reason for longer: unchanged sources are already skipped by ETag or content hash before the LLM is reached, so the cache mostly helps when the same entry text shows up again, for example a changelog page that keeps old entries for weeks and changes only at the top, or retries after a failed run. A week covers that, and the memory cost is small at this volume.
- The cache only saves calls. Whether an entry was already processed is decided from Postgres (the stored change records), not from the cache.

### Who reviews held items, and where

- **Reviewer: the owner, as operator.** There are no other operators and no admin role. Users never see held items.
- **Where: a command in the collector**, for example `python -m collector review`. It lists held items one by one with the source link, the quoted text, the extracted fields and the failed check or low confidence, and lets the reviewer accept, reject or correct each. No web screen: an admin page needs an admin role, which is the early admin work `plan.md` warns against. Revisit if review volume grows or someone else needs to review.
- **Held items never produce alerts** until accepted. The change record carries a status (accepted, pending review, rejected) and the reviewer's decision is kept with it.
- Telling the reviewer that items are waiting: for now the collector logs a count after each run. A proper notification comes with the Stage 3 notifier if needed.

## Decided at build time, 2026-11-22

- **Model: `gemini-2.5-flash`**, Claude's pick after the owner asked for "a model u think would have high availability". The newer `gemini-3.8-flash` was tried first and returned `503 high demand`. Configurable with `LLM_MODEL`. Free-tier limits seen: 5 requests a minute, 20 a day. Details in `design/changelog-extraction.md`.
- **Output storage:** raw answers in `llm_extractions`, changes in `api_changes` with status and review fields (migration V5).

## Not decided here

- When to move to the more accurate model (owner: "faster now, accurate later").
- An evaluation set with expected outputs, to measure precision and recalibrate the thresholds.
