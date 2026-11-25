import { useRuntimeUsage } from './api.ts'

/** What the project's app was seen calling in the last 30 days (decisions/0034), most called first. */
export default function RuntimeUsagePanel({ projectId }: { projectId: string }) {
  const usage = useRuntimeUsage(projectId)
  if (usage.isPending || usage.isError) return null

  return (
    <section aria-labelledby="runtime-heading" className="mt-10">
      <h2 id="runtime-heading" className="text-lg font-semibold">
        Seen in your traffic
      </h2>
      {usage.data.length === 0 ? (
        <p className="mt-1 text-sm text-slate-600">
          Nothing yet. Add the Driftline library to your app with an API key from below. Calls show
          up here a few minutes after your app makes them.
        </p>
      ) : (
        <>
          <p className="mt-1 text-sm text-slate-600">
            Endpoints your app called in the last 30 days. Only counts are sent, never request data.
          </p>
          <ul aria-label="Runtime usage" className="mt-3 divide-y divide-slate-200 rounded border border-slate-200">
            {usage.data.map((e) => (
              <li
                key={`${e.vendorSlug} ${e.method} ${e.path} ${e.apiVersion ?? ''}`}
                className="px-4 py-3 text-sm"
              >
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <span>
                    <span className="font-medium">{e.vendorName}</span>{' '}
                    <span className="font-mono text-xs">
                      {e.method} {e.path}
                    </span>
                    {e.apiVersion && <span className="text-slate-500"> ({e.apiVersion})</span>}
                  </span>
                  <span className="text-slate-600">
                    {e.calls.toLocaleString('en')} {e.calls === 1 ? 'call' : 'calls'}
                    {e.errors > 0 && <span className="text-red-600"> · {e.errors.toLocaleString('en')} errors</span>}
                  </span>
                </div>
                <div className="text-slate-500">Last seen {e.lastSeen.slice(0, 10)}</div>
                {(e.deprecation || e.sunset) && (
                  <div className="mt-1 rounded bg-amber-50 px-2 py-1 text-amber-900">
                    The vendor marks this endpoint as deprecated
                    {e.sunset ? `, sunset ${e.sunset}` : ''}
                  </div>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  )
}
