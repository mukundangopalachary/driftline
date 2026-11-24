import { useAlertSettings } from '../alerts/api.ts'
import { useGithubStatus, useRepositories } from '../repos/api.ts'

type Step = { done: boolean; title: string; detail: string; optional?: boolean }

/**
 * First-run guide on the project page. Each step ticks itself from real data, so it never goes stale.
 * Gone once the two required steps are done. States the beta limits up front (docs/guide.md).
 */
export default function SetupChecklist({
  projectId,
  declaredCount,
}: {
  projectId: string
  declaredCount: number
}) {
  const github = useGithubStatus()
  const repos = useRepositories(projectId)
  const settings = useAlertSettings(projectId)

  const hasRepo = (repos.data?.length ?? 0) > 0
  const hasDelivery = Boolean(settings.data?.slackConfigured || settings.data?.alertEmail)
  const knowsUsage = declaredCount > 0 || hasRepo
  if (settings.isPending || repos.isPending) return null
  if (knowsUsage && hasDelivery) return null

  const steps: Step[] = [
    {
      done: knowsUsage,
      title: 'Tell Driftline which APIs you use',
      detail:
        'Declare a vendor on this page, or connect a GitHub repository and Driftline finds the calls in your code.',
    },
    ...(github.data?.configured
      ? [
          {
            done: hasRepo,
            optional: true,
            title: 'Connect a repository (optional)',
            detail:
              'Finds the exact endpoints you call, so alerts only fire for changes that touch you. Install the GitHub app on your personal account: organizations are not supported yet. Driftline reads your code to find API calls and keeps short snippets with secrets masked, for 30 days.',
          },
        ]
      : []),
    {
      done: hasDelivery,
      title: 'Choose where alerts go',
      detail:
        'Add a Slack incoming webhook under Alert settings. Email alerts are limited during the beta, so Slack is the reliable choice.',
    },
  ]

  return (
    <aside aria-label="Get started" className="mt-6 rounded border border-slate-200 bg-slate-50 p-4">
      <h2 className="text-lg font-semibold">Get started</h2>
      <ol className="mt-2 space-y-2 text-sm">
        {steps.map((s) => (
          <li key={s.title} className="flex gap-2">
            <span aria-hidden="true">{s.done ? '✓' : '○'}</span>
            <span>
              <span className={s.done ? 'text-slate-500 line-through' : 'font-medium'}>
                {s.title}
              </span>
              <span className="sr-only">{s.done ? ' (done)' : ' (to do)'}</span>
              {!s.done && <span className="block text-slate-600">{s.detail}</span>}
            </span>
          </li>
        ))}
      </ol>
    </aside>
  )
}
