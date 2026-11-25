import { useState } from 'react'
import { useLocation } from 'react-router'
import { sessionProblem } from '../projects/api.ts'
import { useApiKeys, useCreateApiKey, useRevokeApiKey } from './api.ts'

const day = (iso: string) => iso.slice(0, 10)

/** Project API keys for runtime observation (decisions/0034). The full key is shown once, right after creating. */
export default function ApiKeysPanel({ projectId }: { projectId: string }) {
  const keys = useApiKeys(projectId)
  const create = useCreateApiKey(projectId)
  const revoke = useRevokeApiKey(projectId)
  const [name, setName] = useState('')
  // A new project's first key arrives through the route, from the create response.
  const location = useLocation()
  const [shown, setShown] = useState<{ name: string; key: string } | null>(
    (location.state as { newKey?: { name: string; key: string } } | null)?.newKey ?? null,
  )
  const [copied, setCopied] = useState(false)

  const active = keys.data?.filter((k) => !k.revokedAt) ?? []
  const problem = sessionProblem(create.error) ?? (create.error ? 'Could not create the key' : null)

  function submit(e: React.FormEvent) {
    e.preventDefault()
    const label = name.trim()
    if (!label) return
    create.mutate(label, {
      onSuccess: (created) => {
        setShown({ name: created.name, key: created.key })
        setCopied(false)
        setName('')
      },
    })
  }

  async function copy(key: string) {
    try {
      await navigator.clipboard.writeText(key)
      setCopied(true)
    } catch {
      // Clipboard blocked. The key is selectable on screen.
    }
  }

  return (
    <section aria-labelledby="api-keys-heading" className="mt-10">
      <h2 id="api-keys-heading" className="text-lg font-semibold">
        API keys
      </h2>
      <p className="mt-1 text-sm text-slate-600">
        Your app uses a key to send runtime usage counts to Driftline. Set it as{' '}
        <code>DRIFTLINE_API_KEY</code>. A key only identifies this project.
      </p>

      {shown && (
        <div role="status" className="mt-3 rounded border border-amber-300 bg-amber-50 p-3 text-sm">
          <p className="font-medium">Copy “{shown.name}” now. It will not be shown again.</p>
          <div className="mt-2 flex flex-wrap items-center gap-2">
            <code aria-label="New API key" className="break-all rounded bg-white px-2 py-1">
              {shown.key}
            </code>
            <button
              type="button"
              onClick={() => copy(shown.key)}
              className="rounded border border-slate-300 bg-white px-2 py-1"
            >
              {copied ? 'Copied' : 'Copy'}
            </button>
            <button
              type="button"
              onClick={() => setShown(null)}
              className="rounded px-2 py-1 text-slate-600 hover:underline"
            >
              I have saved it
            </button>
          </div>
        </div>
      )}

      <form onSubmit={submit} className="mt-3 flex flex-wrap items-start gap-2">
        <label htmlFor="keyName" className="sr-only">
          Key name
        </label>
        <input
          id="keyName"
          value={name}
          onChange={(e) => setName(e.target.value)}
          maxLength={100}
          placeholder="Key name, e.g. production"
          className="w-56 rounded border border-slate-300 px-3 py-1.5 text-sm"
        />
        <button
          type="submit"
          disabled={create.isPending || !name.trim() || active.length >= 5}
          className="rounded bg-slate-900 px-3 py-1.5 text-sm text-white disabled:opacity-50"
        >
          Create key
        </button>
        {active.length >= 5 && (
          <p className="w-full text-sm text-slate-600">
            Five active keys is the limit. Revoke one to create another.
          </p>
        )}
        {problem && (
          <p role="alert" className="w-full text-sm text-red-600">
            {problem}
          </p>
        )}
      </form>

      {keys.data?.length === 0 && <p className="mt-4 text-slate-600">No keys yet.</p>}
      <ul aria-label="API keys" className="mt-4 divide-y divide-slate-200 rounded border border-slate-200">
        {keys.data?.map((k) => (
          <li key={k.id} className="flex items-center justify-between gap-3 px-4 py-3 text-sm">
            <span>
              <span className="font-medium">{k.name}</span>{' '}
              <code className="text-slate-500">{k.keyPrefix}…</code>
              <span className="block text-slate-500">
                Created {day(k.createdAt)} ·{' '}
                {k.lastUsedAt ? `last used ${day(k.lastUsedAt)}` : 'never used'}
                {k.revokedAt && ` · revoked ${day(k.revokedAt)}`}
              </span>
            </span>
            {!k.revokedAt && (
              <button
                type="button"
                aria-label={`Revoke ${k.name}`}
                disabled={revoke.isPending}
                onClick={() => {
                  if (window.confirm(`Revoke “${k.name}”? Apps using it stop reporting.`)) revoke.mutate(k.id)
                }}
                className="text-slate-500 hover:text-red-600 disabled:opacity-50"
              >
                Revoke
              </button>
            )}
          </li>
        ))}
      </ul>
    </section>
  )
}
