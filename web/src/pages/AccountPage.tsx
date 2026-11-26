import { useState } from 'react'
import { Link, Navigate } from 'react-router'
import { useCurrentUser, useDeleteAccount, useLogoutEverywhere } from '../auth/useAuth.ts'

export default function AccountPage() {
  const { data: user } = useCurrentUser()
  const everywhere = useLogoutEverywhere()
  const remove = useDeleteAccount()
  const [confirm, setConfirm] = useState('')

  if (!user) return <Navigate to="/" replace />
  const matches = confirm.trim().toLowerCase() === user.githubLogin.toLowerCase()

  return (
    <section className="max-w-2xl space-y-12">
      <header>
        <h1 className="text-3xl font-extrabold tracking-tight">Account</h1>
        <dl className="mt-4 space-y-1 text-sm">
          <div className="flex gap-3">
            <dt className="w-24 text-quiet">GitHub</dt>
            <dd>{user.githubLogin}</dd>
          </div>
          <div className="flex gap-3">
            <dt className="w-24 text-quiet">Email</dt>
            <dd>{user.email ?? 'none shared by GitHub'}</dd>
          </div>
          <div className="flex gap-3">
            <dt className="w-24 text-quiet">Plan</dt>
            <dd>{user.plan === 'premium' ? 'Premium' : 'Free'}</dd>
          </div>
        </dl>
      </header>

      <section aria-labelledby="sessions">
        <h2 id="sessions" className="text-xl font-bold tracking-tight">
          Sign out everywhere
        </h2>
        <p className="mt-2 max-w-prose text-quiet">
          Ends your session in every browser, including this one. Use it if you left a device signed in.
        </p>
        <button
          type="button"
          onClick={() => everywhere.mutate()}
          disabled={everywhere.isPending}
          className="mt-3 rounded-md border border-slate-300 px-4 py-2 text-sm font-medium hover:bg-paper disabled:opacity-50"
        >
          Sign out everywhere
        </button>
        {everywhere.isError && (
          <p role="alert" className="mt-2 text-sm text-removed">
            Could not sign out everywhere. Try again.
          </p>
        )}
      </section>

      <section aria-labelledby="delete" className="border-t border-slate-200 pt-8">
        <h2 id="delete" className="text-xl font-bold tracking-tight">
          Delete your account
        </h2>
        <p className="mt-2 max-w-prose text-quiet">
          This deletes your projects, connected repositories, scan results, alerts, API keys and runtime data
          now, and it cannot be undone. A record that Driftline read your repositories is kept in our access
          log, and after 30 days your login and the repository names are removed from it. Driftline cannot
          remove its GitHub App from your GitHub account. Do that in your GitHub settings under Applications.
        </p>
        <label htmlFor="confirm" className="mt-4 block text-sm">
          Type your GitHub login, <span className="font-mono">{user.githubLogin}</span>, to confirm
        </label>
        <input
          id="confirm"
          value={confirm}
          onChange={(e) => setConfirm(e.target.value)}
          autoComplete="off"
          className="mt-1 w-64 rounded border border-slate-300 px-3 py-1.5 text-sm"
        />
        <div className="mt-3">
          <button
            type="button"
            disabled={!matches || remove.isPending}
            onClick={() => remove.mutate(confirm.trim())}
            className="rounded-md bg-removed px-4 py-2 text-sm font-semibold text-white disabled:opacity-40"
          >
            Delete my account
          </button>
        </div>
        {remove.isError && (
          <p role="alert" className="mt-2 text-sm text-removed">
            {remove.error.message === 'confirm'
              ? 'That is not your GitHub login.'
              : 'Could not delete the account. Try again.'}
          </p>
        )}
      </section>

      <p>
        <Link to="/" className="text-sm font-medium text-yours underline underline-offset-4">
          Back to home
        </Link>
      </p>
    </section>
  )
}
