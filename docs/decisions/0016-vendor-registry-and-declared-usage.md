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
- Vendors are read-only through the API. Adding one means a new migration for now.

## Open

- Whether `api_version` should be validated per vendor (for example Stripe's date versions) or stay free text.
- Whether an unversioned vendor needs a blank or "latest" option.
- How vendors get added without a migration once there are many (admin tool, or move to a file/collector-fed registry in Stage 2).
- Per-user limits on projects and declarations (none now).
