# 0025: Alert delivery: timing, deduplication, email and Slack

- Date: 2026-11-22
- Decided by: owner (timing, Resend, Slack), Claude (deduplication, delegated as "you choose")
- Status: accepted

## Timing (owner)

Per project, one of three modes:

| Mode | Meaning |
|---|---|
| `digest` | everything in one daily email |
| `high_immediate` | high-severity changes at once, the rest in the daily digest |
| `immediate` | every change at once |

- **Default for free users: `digest`. Default for premium users: `high_immediate`.**
- Users can choose another mode per project.
- A project that has never had a mode chosen follows the owner's tier, so it moves from `digest` to `high_immediate` when the user upgrades, with nothing to migrate. An explicit choice is kept across tier changes. (Claude's way of building "if they buy premium after creating a project ... change it to C".)

## Deduplication and grouping (Claude, delegated)

- **One alert per project per change.** A unique key on (project, change) means a change never alerts the same project twice, even after a restart or re-run.
- **Every send is recorded** per alert, channel and kind (`immediate`, `digest`, `reminder`), with a unique key, so an email or Slack message for the same thing is never sent twice. If a send fails, it is retried on the next run.
- **Only new changes.** A change alerts a project only if it was detected after the project declared that vendor. Older changes still show in the dashboard feed, but a new project does not get a flood of history.
- **Matching at vendor and version level** (Stage 3 has declared usage only): same vendor, and either side's version is unknown, or both versions are equal.
- **Grouping follows `0022`:** free users get one message per vendor update, grouped by change type (for example "Stripe: breaking 0, deprecation 2, additive 47"). Premium users get the changes listed per endpoint. Both come from the same alert rows.
- **One deadline reminder:** for a change with an `effective_date`, one reminder goes out 7 days before the date unless the alert was acknowledged. It respects mute and snooze.
- **Controls:** acknowledged alerts get no reminder; snoozed alerts send nothing until the snooze ends; a muted vendor creates alerts that are visible in the dashboard but sends nothing.
- **Empty digests are not sent.**

## Email provider: Resend (owner, 2026-11-22)

**Brevo was picked first** (Claude, delegated as "Resend or Brevo, whichever is easier to set up"), because it can email anyone without a domain. Then the owner could not sign up: Brevo's sign-in did not redirect back after the OAuth permission. So the owner chose **Resend**.

Checked 2026-11-22 from the providers' own pages and third-party reviews:

| | Brevo | Resend |
|---|---|---|
| Free sending | 300 a day | 100 a day, 3,000 a month |
| Without your own domain | can send to anyone after verifying one sender address with a 6-digit code. Without domain authentication Brevo rewrites the sender to `@brevosend.com` | can only send to the account's own address, from `onboarding@resend.dev`. Other recipients get a 403 |

Consequences:

- Until a domain is verified in Resend, alert email only reaches the owner's own address (the Resend account's email). That is enough for the Stage 3 exit check, a real alert in a real inbox. Sends to other users fail with 403, are recorded as failed, and stop after 5 attempts. Slack works for everyone.
- Verifying a domain lifts this with no code change: set `ALERT_SENDER_EMAIL` to an address on that domain.
- Options considered when Brevo failed: retry Brevo with email and password, Resend, Gmail SMTP with an app password.

## Second channel: Slack incoming webhook (owner)

A project can have one Slack incoming webhook URL. Slack gets the same messages as email, following the project's mode. The URL is a secret (anyone holding it can post to that channel), so the API never returns it in full after it is saved.

## Answered by the owner (2026-11-22)

- **Alert emails go to the user's GitHub primary verified email.** Login asks GitHub for the `user:email` scope in addition to `read:user`. The address is refreshed at each login. A user without a verified primary email gets no email alerts (Slack still works).
- **Free users can pick `digest` or `high_immediate`. `immediate` is premium only.** If a premium user picked `immediate` and later drops to free, the project falls back to `high_immediate`.

## Still open

- How a user becomes premium. Billing is not built (`plan.md` Stage 7), so for now a plan column is set by hand.
- The digest's send time. Claude's default: 08:00 UTC, until users have a time zone setting.
