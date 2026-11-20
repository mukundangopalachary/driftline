import { Link, Navigate } from 'react-router'
import { useCurrentUser } from '../auth/useAuth.ts'

export default function HomePage() {
  const { data: user } = useCurrentUser()
  if (user) return <Navigate to="/projects" replace />
  return (
    <section>
      <h1 className="text-2xl font-semibold">Driftline</h1>
      <p className="mt-2 text-slate-600">
        Watch the APIs you depend on. Get told when a change affects you.
      </p>
      <Link to="/login" className="mt-4 inline-block text-sm underline">
        Sign in to get started
      </Link>
    </section>
  )
}
