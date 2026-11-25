import { zodResolver } from '@hookform/resolvers/zod'
import { useForm, useWatch } from 'react-hook-form'
import { Link, useParams } from 'react-router'
import { z } from 'zod'
import AlertSettingsPanel from '../alerts/AlertSettingsPanel.tsx'
import AlertsPanel from '../alerts/AlertsPanel.tsx'
import SetupChecklist from '../onboarding/SetupChecklist.tsx'
import ReposPanel from '../repos/ReposPanel.tsx'
import ApiKeysPanel from '../runtime/ApiKeysPanel.tsx'
import RuntimeUsagePanel from '../runtime/RuntimeUsagePanel.tsx'
import {
  ApiError,
  sessionProblem,
  useDeclareUsage,
  useProject,
  useRemoveUsage,
  useUsage,
  useVendors,
} from '../projects/api.ts'

const schema = z.object({
  vendorId: z.string().min(1, 'Choose a vendor'),
  // Optional. Blank means the version is unknown.
  apiVersion: z.string().trim().max(50, 'At most 50 characters'),
})
type Form = z.infer<typeof schema>

export default function ProjectPage() {
  const { projectId = '' } = useParams()
  const project = useProject(projectId)
  const vendors = useVendors()
  const usage = useUsage(projectId)
  const declare = useDeclareUsage(projectId)
  const remove = useRemoveUsage(projectId)
  const {
    register,
    handleSubmit,
    reset,
    control,
    formState: { errors },
  } = useForm<Form>({
    resolver: zodResolver(schema),
    defaultValues: { vendorId: '', apiVersion: '' },
  })

  const chosenVendorId = useWatch({ control, name: 'vendorId' })
  const selectedVendor = vendors.data?.find((v) => v.id === chosenVendorId)

  if (project.isPending) return <p className="text-slate-600">Loading…</p>
  if (project.isError) {
    return (
      <section>
        <p role="alert" className="text-red-600">
          Project not found.
        </p>
        <Link to="/projects" className="text-sm underline">
          Back to projects
        </Link>
      </section>
    )
  }

  const declareError =
    sessionProblem(declare.error) ??
    (declare.error instanceof ApiError && declare.error.status === 409
      ? 'Already declared with that version'
      : declare.error instanceof ApiError && declare.error.status === 400
        ? `That version does not look right${selectedVendor?.versionHint ? `. ${selectedVendor.name} versions look like ${selectedVendor.versionHint}` : ''}`
        : declare.error
          ? 'Could not save'
          : null)

  return (
    <section>
      <Link to="/projects" className="text-sm text-slate-600 hover:underline">
        ← Projects
      </Link>
      <h1 className="mt-2 text-2xl font-semibold">{project.data.name}</h1>
      <p className="mt-1 text-slate-600">
        Declare each third-party API this project uses. The version is optional, leave it blank if
        you do not know it.
      </p>

      <form
        onSubmit={handleSubmit((v) => declare.mutate(v, { onSuccess: () => reset() }))}
        className="mt-4 flex flex-wrap items-start gap-2"
        noValidate
      >
        <div>
          <label htmlFor="vendorId" className="sr-only">
            Vendor
          </label>
          <select
            id="vendorId"
            className="rounded border border-slate-300 px-3 py-1.5 text-sm"
            {...register('vendorId')}
          >
            <option value="">Choose a vendor</option>
            {vendors.data?.map((v) => (
              <option key={v.id} value={v.id}>
                {v.name}
              </option>
            ))}
          </select>
          {errors.vendorId && (
            <p role="alert" className="mt-1 text-sm text-red-600">
              {errors.vendorId.message}
            </p>
          )}
        </div>
        <div>
          <label htmlFor="apiVersion" className="sr-only">
            API version
          </label>
          <input
            id="apiVersion"
            placeholder={
              selectedVendor?.versionHint
                ? `API version, e.g. ${selectedVendor.versionHint}`
                : 'API version (optional)'
            }
            className="w-48 rounded border border-slate-300 px-3 py-1.5 text-sm"
            {...register('apiVersion')}
          />
          {errors.apiVersion && (
            <p role="alert" className="mt-1 text-sm text-red-600">
              {errors.apiVersion.message}
            </p>
          )}
        </div>
        <button
          type="submit"
          disabled={declare.isPending}
          className="rounded bg-slate-900 px-3 py-1.5 text-sm text-white disabled:opacity-50"
        >
          Declare
        </button>
        {declareError && (
          <p role="alert" className="w-full text-sm text-red-600">
            {declareError}
          </p>
        )}
      </form>

      {usage.data?.length === 0 && <p className="mt-6 text-slate-600">Nothing declared yet.</p>}
      <ul aria-label="Declared usage" className="mt-6 divide-y divide-slate-200 rounded border border-slate-200">
        {usage.data?.map((u) => (
          <li key={u.id} className="flex items-center justify-between px-4 py-3">
            <span>
              <span className="font-medium">{u.vendorName}</span>{' '}
              <span className="text-slate-500">{u.apiVersion ?? 'version unknown'}</span>
            </span>
            <button
              type="button"
              aria-label={`Remove ${u.vendorName} ${u.apiVersion ?? 'version unknown'}`}
              disabled={remove.isPending}
              onClick={() => remove.mutate(u.id)}
              className="text-sm text-slate-500 hover:text-red-600 disabled:opacity-50"
            >
              Remove
            </button>
          </li>
        ))}
      </ul>

      <SetupChecklist projectId={projectId} declaredCount={usage.data?.length ?? 0} />
      <ReposPanel projectId={projectId} />
      <RuntimeUsagePanel projectId={projectId} />
      <ApiKeysPanel projectId={projectId} />
      <AlertsPanel projectId={projectId} />
      <AlertSettingsPanel projectId={projectId} usage={usage.data ?? []} />
    </section>
  )
}
