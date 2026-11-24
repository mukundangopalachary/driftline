import { useState } from 'react'
import { useSearchParams } from 'react-router'
import { sessionProblem } from '../projects/api.ts'
import {
  type ConnectedRepo,
  type Usage,
  useAvailableRepositories,
  useConnectRepository,
  useGithubStatus,
  useInstallGithub,
  useRemoveRepository,
  useRepositories,
  useRescan,
  useActivity,
  useUsage,
} from './api.ts'

const STATUS_LABEL = {
  queued: 'Waiting to scan',
  running: 'Scanning…',
  succeeded: 'Scanned',
  failed: 'Scan failed',
} as const

function UsageRow({ usage: u }: { usage: Usage }) {
  const [open, setOpen] = useState(false)
  return (
    <>
      <tr className="border-t border-slate-100">
        <td className="py-1 pr-3">{u.vendorName}</td>
        <td className="py-1 pr-3 font-mono text-xs">
          {u.kind === 'model' ? (
            <span>
              <span className="font-sans text-slate-500">model </span>
              {u.model}
            </span>
          ) : (
            `${u.httpMethod ?? 'ANY'} ${u.path}`
          )}
        </td>
        <td className="py-1 font-mono text-xs">
          {u.file}:{u.line}
          {u.snippet && (
            <button
              type="button"
              aria-label={`${open ? 'Hide' : 'Show'} code at ${u.file}:${u.line}`}
              onClick={() => setOpen(!open)}
              className="ml-2 font-sans text-slate-500 hover:underline"
            >
              {open ? 'hide code' : 'code'}
            </button>
          )}
        </td>
      </tr>
      {open && u.snippet && (
        <tr>
          <td colSpan={3} className="pb-2">
            <pre className="overflow-x-auto rounded bg-slate-50 px-3 py-2 text-xs">{u.snippet}</pre>
          </td>
        </tr>
      )}
    </>
  )
}

function UsageList({ projectId, repo }: { projectId: string; repo: ConnectedRepo }) {
  const usage = useUsage(projectId, repo.id, true)
  if (usage.isPending) return <p className="text-sm text-slate-600">Loading…</p>
  if (!usage.data?.length)
    return <p className="text-sm text-slate-600">No vendor API usage found.</p>
  return (
    <table className="mt-2 w-full text-left text-sm">
      <thead className="text-slate-500">
        <tr>
          <th className="py-1 pr-3 font-normal">Vendor</th>
          <th className="py-1 pr-3 font-normal">Endpoint</th>
          <th className="py-1 font-normal">Where</th>
        </tr>
      </thead>
      <tbody>
        {usage.data.map((u) => (
          <UsageRow key={`${u.file}:${u.line}:${u.column}`} usage={u} />
        ))}
      </tbody>
    </table>
  )
}

const ACTION_LABEL: Record<string, string> = {
  'installation.linked': 'GitHub connected',
  'installation.removed': 'GitHub app uninstalled',
  'repository.connected': 'Repository connected',
  'repository.disconnected': 'Repository removed',
  'scan.requested': 'Scan requested',
  'archive.downloaded': 'Code downloaded from GitHub',
  'scan.finished': 'Scan finished',
  'scan.failed': 'Scan failed',
  'usage.viewed': 'Code snippets viewed',
  'scan_data.purged': 'Old scan data deleted',
}
const ACTOR_LABEL = { user: 'you', system: 'Driftline', github: 'GitHub' } as const

function ActivityList({ projectId, repo }: { projectId: string; repo: ConnectedRepo }) {
  const activity = useActivity(projectId, repo.id, true)
  if (activity.isPending) return <p className="text-sm text-slate-600">Loading…</p>
  if (!activity.data?.length) return <p className="text-sm text-slate-600">No activity yet.</p>
  return (
    <ul className="mt-2 space-y-1 text-sm" aria-label={`Activity for ${repo.owner}/${repo.name}`}>
      {activity.data.map((e, i) => (
        <li key={`${e.at}:${i}`} className="flex flex-wrap gap-x-3">
          <time className="text-slate-500" dateTime={e.at}>
            {new Date(e.at).toLocaleString()}
          </time>
          <span>{ACTION_LABEL[e.action] ?? e.action}</span>
          <span className="text-slate-500">by {ACTOR_LABEL[e.actorType]}</span>
          {e.commitSha && (
            <span className="font-mono text-xs text-slate-500">{e.commitSha.slice(0, 7)}</span>
          )}
        </li>
      ))}
    </ul>
  )
}

function RepoRow({ projectId, repo }: { projectId: string; repo: ConnectedRepo }) {
  const [open, setOpen] = useState(false)
  const [showActivity, setShowActivity] = useState(false)
  const rescan = useRescan(projectId)
  const remove = useRemoveRepository(projectId)
  const scan = repo.lastScan
  const label = `${repo.owner}/${repo.name}`
  return (
    <li className="px-4 py-3">
      <div className="flex flex-wrap items-center gap-2">
        <span className="font-medium">{label}</span>
        {repo.defaultBranch && <span className="text-sm text-slate-500">{repo.defaultBranch}</span>}
        {scan && (
          <span className="text-sm text-slate-700">
            {STATUS_LABEL[scan.status]}
            {scan.status === 'succeeded' &&
              `: ${scan.usageCount} ${scan.usageCount === 1 ? 'usage' : 'usages'} in ${scan.filesScanned ?? 0} files`}{' '}
            <span className="font-mono text-xs text-slate-500">{scan.commitSha.slice(0, 7)}</span>
          </span>
        )}
        {!repo.appAccess && (
          <span className="text-sm text-amber-700">No access: connect GitHub again</span>
        )}
        <span className="ml-auto flex gap-3 text-sm">
          {scan?.status === 'succeeded' && (
            <button type="button" onClick={() => setOpen(!open)} className="hover:underline">
              {open ? 'Hide' : 'Show'} usage
            </button>
          )}
          <button type="button" onClick={() => setShowActivity(!showActivity)} className="hover:underline">
            {showActivity ? 'Hide' : 'Show'} activity
          </button>
          <button
            type="button"
            aria-label={`Scan ${label} now`}
            disabled={rescan.isPending || !repo.appAccess}
            onClick={() => rescan.mutate(repo.id)}
            className="hover:underline disabled:opacity-50"
          >
            Scan now
          </button>
          <button
            type="button"
            aria-label={`Remove ${label}`}
            disabled={remove.isPending}
            onClick={() => remove.mutate(repo.id)}
            className="text-slate-500 hover:text-red-600 disabled:opacity-50"
          >
            Remove
          </button>
        </span>
      </div>
      {scan?.status === 'failed' && scan.error && (
        <p className="mt-1 text-sm text-red-700">{scan.error}</p>
      )}
      {scan?.truncated && (
        <p className="mt-1 text-sm text-amber-700">
          The scan stopped early ({scan.truncated === 'max_files' ? 'file limit' : 'time limit'}).
        </p>
      )}
      {open && <UsageList projectId={projectId} repo={repo} />}
      {showActivity && <ActivityList projectId={projectId} repo={repo} />}
    </li>
  )
}

export default function ReposPanel({ projectId }: { projectId: string }) {
  const [params] = useSearchParams()
  const status = useGithubStatus()
  const repos = useRepositories(projectId)
  const [picking, setPicking] = useState(params.get('github') === 'connected')
  const available = useAvailableRepositories(projectId, picking)
  const install = useInstallGithub(projectId)
  const connect = useConnectRepository(projectId)

  if (!status.data) return null
  if (!status.data.configured) {
    return (
      <section className="mt-10">
        <h2 className="text-xl font-semibold">Repositories</h2>
        <p className="mt-2 text-slate-600">
          Repository scanning is not set up on this Driftline server (no GitHub App).
        </p>
      </section>
    )
  }

  const notConnected = available.data?.filter((r) => !r.connected) ?? []
  const error = sessionProblem(connect.error) ?? (connect.error ? connect.error.message : null)

  return (
    <section className="mt-10">
      <div className="flex items-center justify-between">
        <h2 className="text-xl font-semibold">Repositories</h2>
        <div className="flex gap-3 text-sm">
          <button type="button" onClick={() => setPicking(!picking)} className="hover:underline">
            {picking ? 'Done' : 'Add a repository'}
          </button>
          <button
            type="button"
            disabled={install.isPending}
            onClick={() => install.mutate()}
            className="rounded bg-slate-900 px-3 py-1.5 text-white disabled:opacity-50"
          >
            Connect GitHub
          </button>
        </div>
      </div>
      <p className="mt-1 text-sm text-slate-600">
        Driftline reads your code to find which vendor endpoints you call, with file and line. It
        only reads repositories you choose on GitHub and never runs your code.
      </p>

      {picking && (
        <div className="mt-3 rounded border border-slate-200 px-4 py-3">
          {available.isPending && <p className="text-sm text-slate-600">Loading…</p>}
          {available.data && notConnected.length === 0 && (
            <p className="text-sm text-slate-600">
              No more repositories. Use “Connect GitHub” to give Driftline access to others.
            </p>
          )}
          <ul className="space-y-1">
            {notConnected.map((r) => (
              <li key={`${r.owner}/${r.name}`} className="flex items-center gap-3 text-sm">
                <span>
                  {r.owner}/{r.name}
                </span>
                {r.isPrivate && <span className="text-xs text-slate-500">private</span>}
                <button
                  type="button"
                  aria-label={`Connect ${r.owner}/${r.name}`}
                  disabled={connect.isPending}
                  onClick={() => connect.mutate({ owner: r.owner, name: r.name })}
                  className="ml-auto hover:underline disabled:opacity-50"
                >
                  Connect
                </button>
              </li>
            ))}
          </ul>
          {error && (
            <p role="alert" className="mt-2 text-sm text-red-600">
              {error}
            </p>
          )}
        </div>
      )}

      {repos.data && repos.data.length === 0 && !picking && (
        <p className="mt-3 text-slate-600">No repositories connected.</p>
      )}
      {repos.data && repos.data.length > 0 && (
        <ul className="mt-3 divide-y divide-slate-200 rounded border border-slate-200">
          {repos.data.map((r) => (
            <RepoRow key={r.id} projectId={projectId} repo={r} />
          ))}
        </ul>
      )}
    </section>
  )
}
