# 0032: Hosting on managed free tiers (split per service)

- Date: 2026-11-23
- Decided by: owner ("go with B"), from the options Claude researched
- Status: accepted in direction. Providers and the always-on question are open.

## Decision

Driftline is hosted on **managed free tiers, one per piece**, rather than one VM running the whole Compose stack:

- Postgres, Redis and RabbitMQ on managed free plans (candidates seen: Neon or Aiven for Postgres, Upstash for Redis, CloudAMQP for RabbitMQ);
- the API, scan service, collector and the web build on free app platforms (candidates seen: Render, Koyeb).

Options considered: one Oracle Cloud Always Free VM running Compose (fits the whole stack, but free instances can be reclaimed when idle); a small paid VPS (not free).

## Facts checked 2026-11-23 (third-party and vendor sources; check each pricing page before signing up)

- Render and Koyeb free services **sleep** when idle (first request after sleep takes 30 to 60 s). Koyeb's free plan is one small service.
- Fly.io has no free tier for new users. Railway's free credit terms conflict between sources.
- Aiven free Postgres: 1 GB storage, single node. Upstash free Redis: 256 MB, about 500k commands a month. CloudAMQP free RabbitMQ: small plan with connection and queue caps (figures conflict).

## Open (owner)

- **Always-on work.** The collector loop, the scan worker (RabbitMQ consumer) and the API's matcher and notifier timers stop while a free service sleeps. Ways to cover it, none chosen: an outside ping that keeps a service awake (check each platform's terms), running the work as scheduled jobs instead of loops, or one paid service for the workers.
- **Which provider for each piece**, and whether each free plan's limits fit (for example Upstash's command quota against the API's per-request Redis checks: JWT blacklist and rate limits).
- **A domain** for Resend (beta users get no email alerts without one), the GitHub App's public Setup and webhook URLs, and TLS.
- **Backups:** what each managed Postgres free plan offers, and how the restore test (Stage 5 exit criterion) runs there.
