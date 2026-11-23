# Gemini API as a vendor (research)

> Checked 2026-11-23 by Claude, at the owner's request ("do the research"), after the owner's app pulsedesk (which calls Gemini) scanned with 0 usages: Gemini is not one of the watched vendors (`decisions/0018`). Nothing here is decided.

## 1. Machine-readable spec: Google Discovery documents

| Document | URL | Size | Methods | Schemas | `deprecated: true` |
|---|---|---|---|---|---|
| v1beta | `https://generativelanguage.googleapis.com/$discovery/rest?version=v1beta` | 401 KB | 88 | 230 | 35 |
| v1 | `https://generativelanguage.googleapis.com/$discovery/rest?version=v1` | 250 KB | 47 | 144 | 10 |

- Public, no API key needed.
- **Google Discovery format, not OpenAPI.** Each method has `httpMethod`, a path such as `v1beta/models/{modelsId}:generateContent`, parameters, and request and response schema refs. Schemas use JSON-Schema-like fields (`type`, `properties`, `items`, `$ref`, `enum`, `deprecated`, plus `enumDeprecated` per enum value).
- **No ETag or Last-Modified.** The collector would rely on its content hash. A `revision` field carries a date (`20261122`), so the file probably changes daily even when the API does not. Daily snapshots would cost little (about 50 KB compressed). Whether anything besides `revision` changes daily is unchecked.
- The collector's spec diff reads OpenAPI. Gemini needs either a **converter from Discovery to the OpenAPI shape** the diff already understands (paths, methods, parameters, request and response schemas, deprecations), or a separate diff. The converter looks like the smaller job.

## 2. Changelog and deprecations: official Markdown

The docs moved from `ai.google.dev/gemini-api/docs/...` to `aistudio.google.com/docs/...` (301 redirect). Google's `aistudio.google.com/llms.txt` index lists clean Markdown copies:

| Page | URL | Size | Shape |
|---|---|---|---|
| Release notes | `https://aistudio.google.com/docs/changelog.md` | 73 KB, `text/markdown` | `## November 19, 2026` sections with bullet entries, about 155 dated sections |
| Deprecations | `https://aistudio.google.com/docs/deprecations.md` | 19 KB | deprecation and shutdown schedules for models and managed agents |

- No ETag either: content hash.
- The release notes fit the existing `changelog_markdown` path (split into entries, LLM per new entry, `decisions/0021`). Entries appear most days, so this adds LLM calls. The free tier allows 20 a day (`design/changelog-extraction.md`), shared with GitHub's changelog.
- The deprecations page is where the most expensive Gemini change for users lives: a model being shut down.

## 3. JavaScript SDKs

| Package | Latest | Status |
|---|---|---|
| `@google/genai` | 3.6.1 (2026-11-18) | current SDK. `const ai = new GoogleGenAI({ apiKey }); ai.models.generateContent({ model, contents })` |
| `@google/generative-ai` | 0.24.1 (2025-04-29) | older SDK, no release since April 2025. `genAI.getGenerativeModel({ model }).generateContent(...)` |

**`@google/genai`: the table can be generated.** Each public method has two branches, Vertex AI and the Gemini API (`if (this.apiClient.isVertexAI()) { ... } else { ... }`), each with a path template (`formatMap('{model}:generateContent', ...)`) and an `httpMethod`. A first-pass prototype read the Gemini API branch:

- 34 methods found, 26 (76%) map to the v1beta Discovery document, including `models.generateContent`, `models.generateContentStream`, `models.countTokens`, `caches.create`.
- The 8 misses are templates needing per-case handling: upload URLs (`upload/{api_version}/files`), `models.list` (`{models_url}`), tuned-model paths, operations by name.
- Not covered by a method table: chat sessions (`ai.chats.create()` returns an object whose `sendMessage` calls `generateContent`), the Live API (WebSocket), and the Interactions API (separate client classes).

**`@google/generative-ai` uses a factory:** the model object comes from a call (`getGenerativeModel(...)`). The scanner today follows variables bound to clients and plain aliases, not objects returned by calls. Supporting it means teaching the scanner that a call result is a sub-client.

## 4. What pulsedesk actually does

Read through the owner's installed GitHub App, counting call shapes only:

- No Gemini SDK, and no AI SDK at all, in `package.json`.
- One direct REST call: `supabase/functions/ai/index.ts` calls `/v1beta/models/${GEMINI_MODEL}:generateContent`.
- That matches the Discovery document's `POST /v1beta/models/{modelsId}:generateContent` once path parameters are compared by position. **For pulsedesk, URL matching alone would find its Gemini usage.**

## 5. A gap this exposes: which model

The biggest Gemini risk for pulsedesk is a **model shutdown** (deprecations page). Endpoint-level matching sees `models/{model}:generateContent`, not which model. The model name is often in a variable or environment setting (`GEMINI_MODEL` in pulsedesk), which static analysis may not resolve. Matching model shutdowns to usage would need either model names found as string literals, or the user declaring the model. Open.

## Options (owner decides)

| | What | Work | Covers pulsedesk |
|---|---|---|---|
| A. URL-level Gemini | vendor row; Discovery v1beta spec with a converter for the spec diff; release notes and deprecations as Markdown changelogs; scanner profile for `generativelanguage.googleapis.com` URLs | medium | yes (its call is a URL) |
| B. A plus the current SDK | A, plus a generated table for `@google/genai` (clean up the 8 misses) and the `GoogleGenAI` import | medium-large | yes, and apps using the SDK |
| C. B plus the older SDK | B, plus factory-object support in the scanner for `@google/generative-ai` | large | yes, and older apps |

Independent of the choice: whether to track model names (section 5), and whether to watch v1 as well as v1beta.

## Sources

- `https://generativelanguage.googleapis.com/$discovery/rest?version=v1beta` and `?version=v1`
- `https://aistudio.google.com/llms.txt`, `.../docs/changelog.md`, `.../docs/deprecations.md`
- npm registry: `@google/genai` 3.6.1, `@google/generative-ai` 0.24.1
