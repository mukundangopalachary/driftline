# 0022: Free and premium tiers

- Date: 2026-11-22
- Decided by: owner ("one record per type of change for free tier, one record per endpoint change for PREMIUM SUBSCRIPTION")
- Status: accepted (intent). Billing itself is not built.

## Decision

There will be two tiers:

- **Free:** changes are shown and alerted grouped by type of change per vendor update (for example "Stripe October update: breaking, 3 endpoints. Additive, 47 endpoints").
- **Premium (paid subscription):** changes are shown and alerted per endpoint, each with its own type and severity.

## How it is stored (Claude's note, needs the owner's OK)

Vendor changes are collected once and shared by every user, so they cannot be stored differently per customer. The collector stores **one record per endpoint change** (the finest level). The free tier's grouping by type is done when reading, in Stage 3 alerts and the dashboard. This gives both tiers from one copy of the data, and an upgrade shows more detail at once without re-collecting anything.

Per-endpoint alerts only pay off when Driftline knows which endpoints a project calls. With declared usage alone (vendor and version) every endpoint of that vendor counts. Filtering to the endpoints a project really uses comes with the Stage 4 repo scan.

## Not decided here

- Price, billing provider, and when billing is built (`plan.md` has billing in Stage 7).
- What else differs between tiers (number of projects, vendors, alert channels). The current limit of 3 projects per user (`0016`) applies to everyone for now.
- The pricing unit (open in `product.md`).
