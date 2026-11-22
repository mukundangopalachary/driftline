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

## Not decided here

- Which Gemini model, and the cost-versus-accuracy tier.
- Whether the collector calls Gemini directly or through a thin interface or wrapper so the provider can be swapped.
- Where the output is stored (a likely shape: raw model output, model id, prompt version, confidence and review status, next to the change record).
- The confidence threshold below which items wait for manual review.
