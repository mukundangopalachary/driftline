import { Link } from 'react-router'
import type { ChangeType, Severity } from '../alerts/api.ts'
import { deadline, daysUntil } from '../home/format.ts'
import { useHome, type FeedEntry } from '../home/api.ts'
import { useCurrentUser } from '../auth/useAuth.ts'

const TYPE_LABEL: Record<ChangeType, string> = {
  breaking: 'Breaking',
  deprecation: 'Deprecation',
  additive: 'Additive',
  docs_only: 'Docs only',
}

const SEVERITY_STYLE: Record<Severity, string> = {
  high: 'bg-removed-bg text-removed',
  medium: 'bg-amber-100 text-amber-800',
  low: 'bg-slate-100 text-slate-700',
}

function Evidence({ entry }: { entry: FeedEntry }) {
  const g = entry.group
  return (
    <>
      {g.inTraffic > 0 && (
        <span className="rounded bg-added-bg px-2 py-0.5 text-xs font-medium text-added">
          seen in your traffic: {g.trafficCalls.toLocaleString('en')} {g.trafficCalls === 1 ? 'call' : 'calls'} in 30 days
        </span>
      )}
      {g.inCode > 0 && (
        <span className="rounded bg-yours-bg px-2 py-0.5 text-xs font-medium text-yours">
          {g.inCode === g.count ? 'in your code' : `${g.inCode} in your code`}
        </span>
      )}
    </>
  )
}

function Row({ entry }: { entry: FeedEntry }) {
  const g = entry.group
  return (
    <li className="py-3">
      <div className="flex flex-wrap items-center gap-2">
        <span className={`rounded px-2 py-0.5 text-xs font-medium ${SEVERITY_STYLE[g.severity]}`}>{g.severity}</span>
        <span className="font-medium">{g.vendorName}</span>
        <span>
          {TYPE_LABEL[g.changeType]}: {g.count} {g.count === 1 ? 'change' : 'changes'}
        </span>
        <Evidence entry={entry} />
      </div>
      {g.items.length > 0 && (
        <ul className="mt-1 space-y-0.5 pl-1 text-sm text-quiet">
          {g.items.slice(0, 3).map((i) => (
            <li key={i.alertId}>{i.summary}</li>
          ))}
          {g.items.length > 3 && <li>and {g.items.length - 3} more</li>}
        </ul>
      )}
      <div className="mt-1 text-sm text-quiet">
        <Link to={`/projects/${entry.projectId}`} className="text-yours underline underline-offset-2">
          {entry.projectName}
        </Link>
        {' · '}found {g.detectedOn}
        {g.effectiveDate && (
          <span className={daysUntil(g.effectiveDate) <= 7 ? 'font-medium text-removed' : ''}>
            {' · '}deadline {g.effectiveDate} ({deadline(g.effectiveDate)})
          </span>
        )}
      </div>
    </li>
  )
}

function Stat({ value, label }: { value: number; label: string }) {
  return (
    <div>
      <div className="text-3xl font-extrabold tracking-tight">{value.toLocaleString('en')}</div>
      <div className="text-sm text-quiet">{label}</div>
    </div>
  )
}

export default function DashboardPage() {
  const { data: user } = useCurrentUser()
  const home = useHome()
  const name = user?.name ?? user?.githubLogin

  if (home.isPending) return <p className="text-slate-600">Loading…</p>
  if (home.isError) {
    return (
      <p role="alert" className="text-red-600">
        Could not load your home page. Reload to try again.
      </p>
    )
  }
  const h = home.data

  if (h.projects.length === 0) {
    return (
      <section className="max-w-2xl">
        <h1 className="text-3xl font-extrabold tracking-tight">Welcome{name ? `, ${name}` : ''}</h1>
        <p className="mt-3 leading-relaxed text-quiet">
          Create a project, declare the APIs it uses, and the alerts that touch them show up here.
        </p>
        <Link to="/projects" className="mt-5 inline-block rounded-md bg-ink px-5 py-2.5 text-sm font-semibold text-white hover:bg-slate-700">
          Create your first project
        </Link>
      </section>
    )
  }

  return (
    <div className="space-y-12">
      <header>
        <h1 className="text-3xl font-extrabold tracking-tight">{name ? `Hello, ${name}` : 'Home'}</h1>
        <dl className="mt-6 flex flex-wrap gap-x-12 gap-y-4" aria-label="Summary">
          <Stat value={h.openAlerts} label={h.openAlerts === 1 ? 'open alert' : 'open alerts'} />
          <Stat value={h.due.length} label="deadlines in 30 days" />
          <Stat value={h.inCode} label="found in your code" />
          <Stat value={h.inTraffic} label="seen in your traffic" />
        </dl>
      </header>

      {h.due.length > 0 && (
        <section aria-labelledby="due">
          <h2 id="due" className="text-xl font-bold tracking-tight">
            Deadlines coming up
          </h2>
          <ul aria-label="Deadlines" className="mt-2 divide-y divide-slate-200">
            {h.due.map((e) => (
              <Row key={`due-${e.projectId}-${e.group.key}`} entry={e} />
            ))}
          </ul>
        </section>
      )}

      <section aria-labelledby="feed">
        <h2 id="feed" className="text-xl font-bold tracking-tight">
          Latest alerts
        </h2>
        {h.feed.length === 0 ? (
          <p className="mt-2 max-w-prose text-quiet">
            Nothing affects you right now. When a vendor change touches something your projects use, it
            shows up here and in your email.
          </p>
        ) : (
          <ul aria-label="Alerts" className="mt-2 divide-y divide-slate-200">
            {h.feed.map((e) => (
              <Row key={`${e.projectId}-${e.group.key}`} entry={e} />
            ))}
          </ul>
        )}
        {!h.perEndpoint && h.feed.length > 0 && (
          <p className="mt-3 text-sm text-quiet">
            Free accounts see alerts grouped by type. Premium shows each endpoint.
          </p>
        )}
      </section>

      <section aria-labelledby="projects">
        <h2 id="projects" className="text-xl font-bold tracking-tight">
          Your projects
        </h2>
        <ul aria-label="Projects" className="mt-2 divide-y divide-slate-200">
          {h.projects.map((p) => (
            <li key={p.id} className="flex flex-wrap items-baseline justify-between gap-2 py-3">
              <Link to={`/projects/${p.id}`} className="font-medium hover:underline">
                {p.name}
              </Link>
              <span className="text-sm text-quiet">
                {p.openAlerts} {p.openAlerts === 1 ? 'alert' : 'alerts'} · {p.declaredCount} declared ·{' '}
                {p.repositories} {p.repositories === 1 ? 'repository' : 'repositories'} ·{' '}
                {p.endpointsSeen > 0 ? `${p.endpointsSeen} endpoints seen` : p.apiKeys > 0 ? 'waiting for traffic' : 'no API key'}
              </span>
            </li>
          ))}
        </ul>
        <Link to="/projects" className="mt-3 inline-block text-sm font-medium text-yours underline underline-offset-4">
          Manage projects
        </Link>
      </section>
    </div>
  )
}
