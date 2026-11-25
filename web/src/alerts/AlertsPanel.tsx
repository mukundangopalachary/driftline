import { useState } from 'react'
import {
  type AlertGroup,
  type ChangeType,
  type Severity,
  useAcknowledge,
  useAlerts,
  useSnooze,
} from './api.ts'

const TYPE_LABEL: Record<ChangeType, string> = {
  breaking: 'Breaking',
  deprecation: 'Deprecation',
  additive: 'Additive',
  docs_only: 'Docs only',
}

const SEVERITY_STYLE: Record<Severity, string> = {
  high: 'bg-red-100 text-red-800',
  medium: 'bg-amber-100 text-amber-800',
  low: 'bg-slate-100 text-slate-700',
}

function daysUntil(date: string, today = new Date()): number {
  const start = Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate())
  return Math.round((Date.parse(`${date}T00:00:00Z`) - start) / 86_400_000)
}

function when(date: string): string {
  const days = daysUntil(date)
  if (days < 0) return `${date}, already passed`
  if (days === 0) return `${date}, today`
  if (days === 1) return `${date}, tomorrow`
  return `${date}, in ${days} days`
}

function GroupRow({ group, projectId }: { group: AlertGroup; projectId: string }) {
  const acknowledge = useAcknowledge(projectId)
  const snooze = useSnooze(projectId)
  const [open, setOpen] = useState(false)
  const busy = acknowledge.isPending || snooze.isPending
  const label = `${group.vendorName} ${TYPE_LABEL[group.changeType]}`

  return (
    <li className="px-4 py-3">
      <div className="flex flex-wrap items-center gap-2">
        <span
          className={`rounded px-2 py-0.5 text-xs font-medium ${SEVERITY_STYLE[group.severity]}`}
        >
          {group.severity}
        </span>
        <span className="font-medium">{group.vendorName}</span>
        <span>
          {TYPE_LABEL[group.changeType]}: {group.count} {group.count === 1 ? 'change' : 'changes'}
        </span>
        <span className="text-sm text-slate-500">found {group.detectedOn}</span>
        {group.effectiveDate && (
          <span className="text-sm text-slate-700">deadline {when(group.effectiveDate)}</span>
        )}
        {group.inCode > 0 && (
          <span className="rounded bg-sky-100 px-2 py-0.5 text-xs font-medium text-sky-800">
            {group.inCode === group.count ? 'in your code' : `${group.inCode} in your code`}
          </span>
        )}
        {group.inTraffic > 0 && (
          <span className="rounded bg-emerald-100 px-2 py-0.5 text-xs font-medium text-emerald-800">
            seen in your traffic: {group.trafficCalls.toLocaleString('en')}{' '}
            {group.trafficCalls === 1 ? 'call' : 'calls'} in 30 days
          </span>
        )}
        {group.muted && <span className="text-xs text-slate-500">(vendor muted)</span>}
        {group.snoozedUntil && (
          <span className="text-xs text-slate-500">
            (snoozed until {group.snoozedUntil.slice(0, 10)})
          </span>
        )}
        {group.acknowledged && <span className="text-xs text-slate-500">(acknowledged)</span>}
        <span className="ml-auto flex gap-3 text-sm">
          {group.items.length > 0 && (
            <button type="button" onClick={() => setOpen(!open)} className="hover:underline">
              {open ? 'Hide' : 'Show'} endpoints
            </button>
          )}
          {!group.acknowledged && (
            <>
              <button
                type="button"
                aria-label={`Acknowledge ${label}`}
                disabled={busy}
                onClick={() => acknowledge.mutate(group.alertIds)}
                className="hover:underline disabled:opacity-50"
              >
                Acknowledge
              </button>
              <button
                type="button"
                aria-label={`Snooze ${label} for 7 days`}
                disabled={busy}
                onClick={() => snooze.mutate({ alertIds: group.alertIds, days: 7 })}
                className="hover:underline disabled:opacity-50"
              >
                Snooze 7 days
              </button>
            </>
          )}
        </span>
      </div>
      {open && (
        <ul className="mt-2 space-y-2 border-l-2 border-slate-200 pl-3 text-sm">
          {group.items.map((item) => (
            <li key={item.alertId}>
              <div>{item.summary}</div>
              {item.endpoints && !item.summary.includes(item.endpoints) && (
                <div className="text-slate-600">{item.endpoints}</div>
              )}
              {item.locations.length > 0 && (
                <div className="text-sky-800">
                  Used in your code:{' '}
                  <span className="font-mono text-xs">{item.locations.join(', ')}</span>
                </div>
              )}
              {item.trafficCalls > 0 && (
                <div className="text-emerald-800">
                  Your app called this {item.trafficCalls.toLocaleString('en')}{' '}
                  {item.trafficCalls === 1 ? 'time' : 'times'} in the last 30 days
                </div>
              )}
              <a
                href={item.sourceUrl}
                target="_blank"
                rel="noreferrer noopener"
                className="text-slate-500 underline"
              >
                Source
              </a>
            </li>
          ))}
          {group.hiddenItems > 0 && (
            <li className="text-slate-500">…and {group.hiddenItems} more</li>
          )}
        </ul>
      )}
    </li>
  )
}

export default function AlertsPanel({ projectId }: { projectId: string }) {
  const [showAcknowledged, setShowAcknowledged] = useState(false)
  const alerts = useAlerts(projectId, showAcknowledged)
  const groups = alerts.data?.groups ?? []
  const deadlines = groups
    .filter((g) => g.effectiveDate && !g.acknowledged && daysUntil(g.effectiveDate) >= 0)
    .sort((a, b) => (a.effectiveDate ?? '').localeCompare(b.effectiveDate ?? ''))

  return (
    <section className="mt-10">
      <div className="flex items-center justify-between">
        <h2 className="text-xl font-semibold">Alerts</h2>
        <label className="flex items-center gap-2 text-sm text-slate-600">
          <input
            type="checkbox"
            checked={showAcknowledged}
            onChange={(e) => setShowAcknowledged(e.target.checked)}
          />
          Show acknowledged
        </label>
      </div>

      {alerts.isPending && <p className="mt-2 text-slate-600">Loading…</p>}
      {alerts.isError && (
        <p role="alert" className="mt-2 text-red-600">
          Could not load alerts.
        </p>
      )}

      {deadlines.length > 0 && (
        <div className="mt-4 rounded border border-amber-200 bg-amber-50 px-4 py-3">
          <h3 className="font-medium">Upcoming deadlines</h3>
          <ul className="mt-1 text-sm">
            {deadlines.map((g) => (
              <li key={g.key}>
                {g.vendorName}: {g.count} {TYPE_LABEL[g.changeType].toLowerCase()}{' '}
                {g.count === 1 ? 'change' : 'changes'}, {when(g.effectiveDate ?? '')}
              </li>
            ))}
          </ul>
        </div>
      )}

      {alerts.data && groups.length === 0 && (
        <p className="mt-2 text-slate-600">
          No alerts. Changes found from now on show up here: for the APIs declared above, and for
          what your connected repositories call.
        </p>
      )}
      {groups.length > 0 && (
        <ul className="mt-4 divide-y divide-slate-200 rounded border border-slate-200">
          {groups.map((g) => (
            <GroupRow key={g.key} group={g} projectId={projectId} />
          ))}
        </ul>
      )}
      {alerts.data && !alerts.data.perEndpoint && groups.length > 0 && (
        <p className="mt-2 text-sm text-slate-500">
          Premium lists every affected endpoint for each change.
        </p>
      )}
    </section>
  )
}
