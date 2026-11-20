# 0016: Vendor registry and declared usage

- Date: 2026-11-20
- Decided by: owner chose the registry model (option A). Table shape, seed list and limits are Claude's choices, owner can change any.
- Status: accepted

## Decision (owner)

Vendors are a **curated `vendors` table, seeded by a Flyway migration**. Users pick a vendor from the list. They cannot type a free-text vendor. Rejected: a repo file loaded at startup (B), free-text names (C).

## Claude's choices

- `vendors`: `id`, `slug` (unique, lowercase, check constraint), `name`, `created_at`. Nothing else yet. Spec URL, changelog source and other collector fields wait for Stage 2, which decides the registry's source format.
- `projects`: owned by one user (`user_id`, cascade on user delete). Name 1 to 100 characters, trimmed, unique per user.
- `declared_usage`: `project_id` (cascade), `vendor_id` (restrict, so a vendor in use cannot be deleted), `api_version` (free text, 1 to 50 characters, required). Unique on project + vendor + version, so one project can declare two versions of the same vendor.
- Seed list (starting point only): Stripe, GitHub, Twilio, SendGrid, Slack, Shopify, OpenAI, Anthropic. Chosen as well-known names. **Not verified** whether each publishes a public OpenAPI spec or a usable changelog. Stage 2 picks the first monitored vendors after checking.
- API (all need login and CSRF on writes): `GET /api/vendors`, `GET/POST /api/projects`, `GET/DELETE /api/projects/{id}`, `GET/POST /api/projects/{id}/usage`, `DELETE /api/projects/{id}/usage/{usageId}`.
- Another user's project returns 404, same as a missing one, so ids cannot be probed.
- Vendors are read-only through the API.

## Decided later, 2026-11-20 (owner)

- **Version is validated per vendor.** `vendors.version_pattern` (regex) and `version_hint` (example shown in the UI). A vendor with no rule accepts any text.
- **Version may be left blank.** Blank means unknown, stored as null. Unknown can be declared once per vendor per project.
- **At most 3 projects per user.** Setting `driftline.limits.max-projects-per-user`. The 4th gets 422. Deleting a project frees a slot. No limit on declarations yet.

### Version formats (Claude's work, checked against vendor docs 2026-11-20)

| Vendor | Rule | Source |
|---|---|---|
| Stripe | `YYYY-MM-DD`, optional `.codename` (`2024-09-30.acacia`) | docs.stripe.com/api-versions |
| GitHub | `YYYY-MM-DD` (`2022-11-28`) | docs.github.com REST API versions |
| Shopify | `YYYY-MM`, months 01, 04, 07, 10 only | shopify.dev API versioning |
| Anthropic | `YYYY-MM-DD` (`2023-06-01`) | platform.claude.com API versioning |
| OpenAI | `v<number>` (`v1`) | only a search snippet, weakly sourced |
| Twilio, SendGrid, Slack | **not verified**, free text | |

Shopify also has an unstable version and release candidates. Their handles were not verified, so they are rejected for now. Rules are in migration V4. The patterns are shaped by what the docs show, so a vendor changing its scheme means a new migration.

## Adding vendors: keep migrations (owner, 2026-11-20)

New vendors and version rules are added as Flyway migrations. Rejected for now: a registry file synced at startup, an admin screen, collector-fed. Reason: few vendors, and an admin screen is the over-building the plan warns about. Revisit when Stage 2 decides its source registry format. The table stays the same, so switching later needs no data migration. Cost accepted: each vendor or rule change needs a deploy.

## Open

- Vendors with no verified rule (Twilio, SendGrid, Slack). OpenAI's rule needs a firmer source.
- Revisit how vendors are added once Stage 2 picks its registry format.
- Per-user limit on declarations (none now).
