# 0029: Gemini as a vendor: spec, changelogs, current SDK, model names

- Date: 2026-11-23
- Decided by: owner ("go with B, track model names, v1beta only"), from the options in `research/gemini.md`
- Status: accepted

## Decision

- **Option B:** Gemini is added as a vendor with
  - the **v1beta** Discovery document as its spec (v1 is not watched), converted for the spec diff;
  - the **release notes** and **deprecations** pages (Google's Markdown copies) as changelogs through the LLM step (`0021`);
  - a generated method table for the **current SDK `@google/genai`**, and Gemini URLs in code.
  - The older SDK `@google/generative-ai` is not covered (its factory pattern needs scanner work, option C).
- **Model names are tracked.** The biggest Gemini risk for an app is a model being shut down, which endpoint matching cannot see.

## How model names are tracked (Claude's design, owner can change)

- **In code:** the scan records Gemini model names written as string literals (`'gemini-2.5-flash'`, `'models/gemini-2.5-flash'`, including fallbacks such as `env.get('GEMINI_MODEL') ?? 'gemini-2.5-flash'`), with file and line, in files that also use Gemini (a client or a Gemini URL). A model that only lives in an environment variable is not visible to the scan.
- **In changes:** the LLM step also extracts the model names a changelog entry names (`models`), stored on the change, so a shutdown can later be matched to the models a project uses. The matching itself comes with the matcher upgrade (Stage 4 step 5).

## Open

- Declaring a model by hand on a project (for models that live only in environment variables).
- Model names for other vendors (OpenAI's `gpt-...`), using the same mechanism.
