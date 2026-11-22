import { useState } from 'react'
import type { Usage } from '../projects/api.ts'
import { ApiError, sessionProblem } from '../projects/api.ts'
import { type AlertMode, useAlertSettings, useMute, useSetAlertMode, useSetSlack } from './api.ts'

const MODE_LABEL: Record<AlertMode, string> = {
  digest: 'Daily digest',
  high_immediate: 'High severity at once, the rest in the daily digest',
  immediate: 'Every change at once',
}

export default function AlertSettingsPanel({
  projectId,
  usage,
}: {
  projectId: string
  usage: Usage[]
}) {
  const settings = useAlertSettings(projectId)
  const setMode = useSetAlertMode(projectId)
  const setSlack = useSetSlack(projectId)
  const mute = useMute(projectId)
  const [slackUrl, setSlackUrl] = useState('')

  // Render nothing until a real settings object arrives (also guards against an unexpected reply).
  if (!settings.data || !(settings.data.effectiveMode in MODE_LABEL)) return null
  const s = settings.data
  const vendors = [...new Map(usage.map((u) => [u.vendorId, u.vendorName])).entries()]
  const slackError =
    sessionProblem(setSlack.error) ??
    (setSlack.error instanceof ApiError && setSlack.error.status === 400
      ? 'Use a Slack incoming webhook URL (https://hooks.slack.com/...)'
      : setSlack.error
        ? 'Could not save'
        : null)

  return (
    <section className="mt-10">
      <h2 className="text-xl font-semibold">Alert settings</h2>

      <div className="mt-3">
        <label htmlFor="alertMode" className="block text-sm font-medium">
          When to send
        </label>
        <select
          id="alertMode"
          value={s.alertMode ?? ''}
          disabled={setMode.isPending}
          onChange={(e) => setMode.mutate((e.target.value || null) as AlertMode | null)}
          className="mt-1 rounded border border-slate-300 px-3 py-1.5 text-sm"
        >
          <option value="">Plan default ({MODE_LABEL[s.effectiveMode].toLowerCase()})</option>
          {s.allowedModes.map((m) => (
            <option key={m} value={m}>
              {MODE_LABEL[m]}
            </option>
          ))}
        </select>
        {!s.allowedModes.includes('immediate') && (
          <p className="mt-1 text-sm text-slate-500">Every change at once needs premium.</p>
        )}
      </div>

      <p className="mt-4 text-sm">
        Email:{' '}
        {s.alertEmail ? (
          <span className="font-medium">{s.alertEmail}</span>
        ) : (
          <span className="text-slate-600">
            none. Your GitHub account has no verified primary email, so alerts go to Slack only.
          </span>
        )}
      </p>

      <div className="mt-4">
        <label htmlFor="slackUrl" className="block text-sm font-medium">
          Slack incoming webhook
        </label>
        {s.slackConfigured ? (
          <p className="mt-1 text-sm">
            Connected ({s.slackHint}){' '}
            <button
              type="button"
              disabled={setSlack.isPending}
              onClick={() => setSlack.mutate(null)}
              className="text-slate-600 hover:text-red-600 disabled:opacity-50"
            >
              Remove
            </button>
          </p>
        ) : (
          <form
            className="mt-1 flex flex-wrap gap-2"
            onSubmit={(e) => {
              e.preventDefault()
              setSlack.mutate(slackUrl, { onSuccess: () => setSlackUrl('') })
            }}
          >
            <input
              id="slackUrl"
              value={slackUrl}
              onChange={(e) => setSlackUrl(e.target.value)}
              placeholder="https://hooks.slack.com/services/..."
              className="w-96 max-w-full rounded border border-slate-300 px-3 py-1.5 text-sm"
            />
            <button
              type="submit"
              disabled={setSlack.isPending || !slackUrl.trim()}
              className="rounded bg-slate-900 px-3 py-1.5 text-sm text-white disabled:opacity-50"
            >
              Connect
            </button>
            {slackError && (
              <p role="alert" className="w-full text-sm text-red-600">
                {slackError}
              </p>
            )}
          </form>
        )}
      </div>

      {vendors.length > 0 && (
        <fieldset className="mt-4">
          <legend className="text-sm font-medium">
            Muted vendors (alerts stay here, nothing is sent)
          </legend>
          {vendors.map(([vendorId, name]) => (
            <label key={vendorId} className="mr-4 inline-flex items-center gap-2 text-sm">
              <input
                type="checkbox"
                checked={s.mutedVendorIds.includes(vendorId)}
                disabled={mute.isPending}
                onChange={(e) => mute.mutate({ vendorId, muted: e.target.checked })}
              />
              {name}
            </label>
          ))}
        </fieldset>
      )}
    </section>
  )
}
