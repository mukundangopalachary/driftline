# Driftline user guide

Driftline tells you when a change to an API you use affects you. This guide covers setting up a project and what to expect. Driftline is in beta, and the limits below are real.

## Set up a project

1. **Sign in with GitHub.** Driftline asks for your email address (to send alerts) and nothing else at sign-in.
2. **Create a project** (up to 3). A project is one product or codebase.
3. **Tell Driftline which APIs you use.** Pick one of two ways, or both:
   - **Declare it.** Choose a vendor and, if you know it, the API version. Every change to that vendor is then relevant to you.
   - **Connect a repository.** Driftline finds the exact endpoints and models your code uses, so alerts only fire for changes that touch them.
4. **Choose where alerts go** (Alert settings on the project page).

The "Get started" box on a new project page tracks these steps and disappears when the required ones are done.

## Vendors and languages

- Vendors watched: GitHub, Stripe, OpenAI, Google Gemini.
- Repository scans read TypeScript. Other languages are not scanned: declare those APIs by hand.
- The scanner misses calls built dynamically (a URL assembled at runtime, a client hidden behind your own wrapper). Declaring the vendor covers what a scan misses.

## Connecting a repository

1. On the project page, connect GitHub. This installs the Driftline GitHub App with read-only access, on your **personal account**. Organizations are not supported yet.
2. Choose a repository. Driftline scans the default branch right away, and again after each push to it. "Scan now" rescans on demand.
3. "Show usage" lists each vendor call with file and line. "Show activity" lists every time Driftline or you accessed the repository.

**What Driftline does with your code**
- It downloads the commit's archive, scans it, and discards the archive. It never runs your code.
- It stores the vendor, endpoint, file path, line, and 1 to 3 lines of code around each call, with secrets masked (key-shaped strings, `Bearer` values, URL query strings).
- Usage from scans older than 30 days is deleted. The newest scan of each repository is always kept.
- Removing a repository deletes its scans and usage at once.
- Every access is recorded in the repository's activity list. Records are kept for a year.

## Alerts

Driftline sends an alert when a vendor change matches what you use. Severity comes from the type of change (breaking, deprecation, additive, docs only), set by code rather than by a model.

- **When:** Daily digest (default on the free tier), high severity at once, or every change at once. Choose under Alert settings. Digests go out at 08:00 UTC and empty digests are not sent.
- **Deadline reminders:** for a change with an effective date, one reminder arrives 7 days before unless you acknowledged the alert.
- **Controls:** acknowledge an alert to stop reminders, snooze it, or mute a vendor (its alerts still show in the dashboard but send nothing).
- **Free and premium:** free groups changes by type per vendor update. Premium lists each endpoint separately. Billing does not exist yet.

### Where alerts go

- **Slack:** add an incoming webhook URL under Alert settings. This is the reliable channel during the beta.
- **Email:** sent to your GitHub primary email, but during the beta email only reaches the operator's own address until a sending domain is verified. Do not rely on it yet.

## Known limits

- GitHub installs on personal accounts only.
- TypeScript scanning only; four vendors.
- Email alerts are restricted (above).
- No account deletion screen yet. To delete your data, ask the operator.
- Self-hosting is possible but not documented beyond the README.

## Questions and problems

Tell the person who invited you to the beta. Include the project name and, for a scan problem, the repository and time.
