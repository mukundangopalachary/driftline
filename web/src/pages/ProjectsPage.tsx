import { zodResolver } from '@hookform/resolvers/zod'
import { useForm } from 'react-hook-form'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { z } from 'zod'
import {
  ApiError,
  sessionProblem,
  useCreateProject,
  useDeleteProject,
  useProjects,
} from '../projects/api.ts'

const schema = z.object({
  name: z.string().trim().min(1, 'Enter a name').max(100, 'At most 100 characters'),
})
type Form = z.infer<typeof schema>

export default function ProjectsPage() {
  // Set by the API when connecting GitHub failed (for example an installation on someone else's account).
  const [params] = useSearchParams()
  const githubError = params.get('github_error')
  const projects = useProjects()
  const create = useCreateProject()
  const navigate = useNavigate()
  const remove = useDeleteProject()
  const {
    register,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<Form>({ resolver: zodResolver(schema) })

  const onSubmit = handleSubmit((values) =>
    create.mutate(values.name, {
      onSuccess: (project) => {
        reset()
        // The first API key is shown once, on the project page.
        if (project.apiKey) {
          navigate(`/projects/${project.id}`, { state: { newKey: { name: 'default', key: project.apiKey } } })
        }
      },
    }),
  )

  const createError =
    sessionProblem(create.error) ??
    (create.error instanceof ApiError && create.error.status === 409
      ? 'You already have a project with that name'
      : create.error instanceof ApiError && create.error.status === 422
        ? 'You can have at most 3 projects. Delete one to add another.'
        : create.error
          ? 'Could not create the project'
          : null)

  return (
    <section>
      <h1 className="text-2xl font-semibold">Projects</h1>
      {githubError && (
        <p
          role="alert"
          className="mt-2 rounded border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700"
        >
          Could not connect GitHub: {githubError}
        </p>
      )}

      <form onSubmit={onSubmit} className="mt-4 flex items-start gap-2" noValidate>
        <div>
          <label htmlFor="name" className="sr-only">
            Project name
          </label>
          <input
            id="name"
            placeholder="New project name"
            className="w-64 rounded border border-slate-300 px-3 py-1.5 text-sm"
            {...register('name')}
          />
          {errors.name && (
            <p role="alert" className="mt-1 text-sm text-red-600">
              {errors.name.message}
            </p>
          )}
          {createError && (
            <p role="alert" className="mt-1 text-sm text-red-600">
              {createError}
            </p>
          )}
        </div>
        <button
          type="submit"
          disabled={create.isPending}
          className="rounded bg-slate-900 px-3 py-1.5 text-sm text-white disabled:opacity-50"
        >
          Create project
        </button>
      </form>

      {projects.isPending && <p className="mt-6 text-slate-600">Loading…</p>}
      {projects.isError && (
        <p role="alert" className="mt-6 text-red-600">
          Could not load projects.
        </p>
      )}
      {projects.data?.length === 0 && (
        <p className="mt-6 text-slate-600">
          No projects yet. Create one to declare the APIs it uses.
        </p>
      )}
      <ul className="mt-6 divide-y divide-slate-200 rounded border border-slate-200">
        {projects.data?.map((p) => (
          <li key={p.id} className="flex items-center justify-between px-4 py-3">
            <div>
              <Link to={`/projects/${p.id}`} className="font-medium hover:underline">
                {p.name}
              </Link>
              <p className="text-sm text-slate-500">
                {p.declaredCount} declared {p.declaredCount === 1 ? 'API' : 'APIs'}
              </p>
            </div>
            <button
              type="button"
              aria-label={`Delete ${p.name}`}
              disabled={remove.isPending}
              onClick={() => {
                if (window.confirm(`Delete "${p.name}" and its declared APIs?`)) remove.mutate(p.id)
              }}
              className="text-sm text-slate-500 hover:text-red-600 disabled:opacity-50"
            >
              Delete
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}
