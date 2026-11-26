# 0035: Account deletion and daily account cleanup

- Status: built
- Decided by: owner, in `0033` (the audit trail stays and its names are nulled after 30 days). Claude chose the mechanics below.

## Decision

- **Delete now.** `DELETE /api/auth/account` with the user's GitHub login typed as confirmation. The user row is deleted and foreign keys remove projects, repositories, scans, usage, alerts, API keys, runtime data, installations and refresh tokens at once (`0031`). All of the user's sessions are revoked.
- **The audit trail stays.** The deletion is recorded (`account.deleted`). `account_deletions` (migration V15, no foreign keys) remembers the user id and their project ids. After 30 days the daily job nulls `actor_user_id`, `repo_owner` and `repo_name` in the events of that user and those projects and removes the bookkeeping row. The rows stay until the one-year retention (`0033`).
- **Refresh tokens that have expired are deleted daily** (the same job, 03:45 UTC). This closes the "purge expired refresh tokens" item from `0009`.
- **The GitHub App stays installed on the user's GitHub account.** Driftline cannot remove it for them, so the account page says where to do it. Nothing about the installation is read after deletion.
- **UI:** an account page at `/account` (reached from the signed-in user's name): sign out everywhere, and delete the account with a typed confirmation.

## Not built

- No grace period or undo. Deletion is immediate and final.
- No email to the user about the deletion.
