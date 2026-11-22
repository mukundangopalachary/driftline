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

## Not decided here

- Which Gemini model exactly (tier decided above).
- Where the output is stored (a likely shape: raw model output, model id, prompt version, confidence and review status, next to the change record).
- Where items held for review show up and who reviews them.
- Cache key (likely a hash of input text, model id and prompt version) and cache lifetime.
