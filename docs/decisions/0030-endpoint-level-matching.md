# 0030: Endpoint-level and model-level matching from repository scans

- Date: 2026-11-23
- Decided by: owner (start Stage 4 step 5); the matching rules below are Claude's, owner can change them
- Status: accepted

## What changed

The impact matcher (`0024`) now also uses what repository scans found in a project's code (`0026`), not only declared vendors.

| Source of usage | When it alerts | Label | Where |
|---|---|---|---|
| Declared vendor (Stage 3) | every accepted change of that vendor and version (vendor level, as before) | `declared` | none |
| Found in code (Stage 4) | only a change that touches an **endpoint the code calls** or a **model the code uses** | `code` | file and line, per repository |

## Rules (Claude's choices)

- **Endpoint hit:** the change lists an endpoint with the same path as a call in the code, path parameters compared by position (`/v1/things/{id}` equals `/v1/things/{thing_id}`), and the same HTTP method unless either side does not say (a URL whose method the scanner could not see).
- **Model hit:** the change names a model (`api_changes.models`, from the LLM step, `0029`) that the code writes as a string.
- **Which scan:** the newest successful scan of each connected repository. Usage a later scan no longer finds does not alert.
- **Only new changes:** changes known after the repository was connected, as for declarations (`0025`).
- **One alert per project per change.** If a change both matches a declared vendor and hits the code, it gets the more specific label `code`, with its locations. A declared vendor's other changes still alert as `declared`.
- **API versions:** found usage has no API version, so it matches every version of the vendor's spec, like a declaration with the version left blank.
- **Locations** are copied into `alert_locations` (migration V10) when the change is matched, so they survive rescans, which replace found usage.
- **Messages:** premium messages list "Used in your code: repo/file:line" per change. Free messages add "Found in your code: N changes" per vendor, without file names (`0022` keeps per-endpoint detail for premium). The dashboard shows an "in your code" badge on groups for everyone, and the locations on premium items.

## Known gaps

- A change matched before a scan finished (for example right after connecting a repository) is matched against the previous scan, or none. It is not rechecked when the scan finishes.
- Model aliases (`gemini-flash-latest`) are compared as written; a shutdown notice naming the model behind the alias does not match (`research/gemini.md`).
- Calls through wrapper functions in other files are not found (`0027`).
