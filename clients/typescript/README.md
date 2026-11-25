# @driftline/runtime

Tells Driftline which vendor API endpoints your app really calls, so an API change is flagged when it touches
something you use. Counts only: no request or response bodies, no query strings, no tokens, no hostnames.

The package name is a placeholder and the package is not published yet (`"private": true`). Until then install it
from the folder: `pnpm add /path/to/driftline/clients/typescript`.

## Use

```ts
import { observe } from '@driftline/runtime'

const driftline = observe({
  apiKey: process.env.DRIFTLINE_API_KEY!, // a project key (dlk_...), from the project page in Driftline
  endpoint: 'http://localhost:8081',      // your Driftline; the default hosted address does not exist yet
})

// on shutdown
await driftline.stop()
```

Call `observe` once, before the first vendor call. It wraps the global `fetch`, so it sees what goes through
`fetch`: the OpenAI, Gemini and GitHub (Octokit) SDKs, and your own calls. It sends one batch a minute and never
throws into your code or keeps the process alive.

**Stripe's Node SDK uses `node:https` by default, which is not seen.** Create the client after `observe()` with the
fetch-based HTTP client: `new Stripe(key, { httpClient: Stripe.createFetchHttpClient() })`. Other libraries that bring
their own HTTP client are not seen either.

## What is sent

Per minute, a list of counters: vendor, HTTP method, path, status class (`2xx`, `4xx`...), the API version header
you set (Stripe, GitHub), call count, and the response's `Deprecation` and `Sunset` headers. The path is the
vendor's own spec path (`/repos/:id/:id/issues/:id`), never the real one: repository names and ids are not kept. A
path the vendor's specs do not have keeps only words the vendor itself uses, and every other segment becomes `:id`.

The vendor paths are generated from the specs: `scripts/generate-path-templates.py` (run it from the Driftline repo
when the specs change; it also writes the list the API checks against).

Vendors watched: Stripe, OpenAI, GitHub, Gemini. Calls to any other host are ignored.
