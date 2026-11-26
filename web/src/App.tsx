import { Link, Navigate, Outlet, Route, Routes } from 'react-router'
import { useCurrentUser, useLogout } from './auth/useAuth.ts'
import AccountPage from './pages/AccountPage.tsx'
import AboutPage from './pages/AboutPage.tsx'
import HomePage from './pages/HomePage.tsx'
import HowItWorksPage from './pages/HowItWorksPage.tsx'
import LoginPage from './pages/LoginPage.tsx'
import ProjectPage from './pages/ProjectPage.tsx'
import ProjectsPage from './pages/ProjectsPage.tsx'

function UserMenu() {
  const { data: user, isPending } = useCurrentUser()
  const logout = useLogout()

  if (isPending) return null
  if (!user) {
    return (
      <Link to="/login" className="text-sm text-slate-600 hover:text-slate-900">
        Sign in
      </Link>
    )
  }
  return (
    <div className="flex items-center gap-3 text-sm">
      <Link to="/account" className="text-slate-700 hover:underline">
        {user.githubLogin}
      </Link>
      <button
        type="button"
        onClick={() => logout.mutate()}
        disabled={logout.isPending}
        className="text-slate-600 hover:text-slate-900 disabled:opacity-50"
      >
        Sign out
      </button>
    </div>
  )
}

/** Signed-in users get their own pages; visitors get the public ones. */
function PrimaryLinks() {
  const { data: user } = useCurrentUser()
  const links = user
    ? [
        ['/', 'Home'],
        ['/projects', 'Projects'],
      ]
    : [
        ['/how-it-works', 'How it works'],
        ['/about', 'About'],
      ]
  return links.map(([to, label]) => (
    <Link key={to} to={to} className="hidden text-sm text-quiet hover:text-ink sm:inline">
      {label}
    </Link>
  ))
}

/** Pages that need a signed-in user. Signed-out visitors go to the login page. */
function RequireLogin() {
  const { data: user, isPending } = useCurrentUser()
  if (isPending) return null
  return user ? <Outlet /> : <Navigate to="/login" replace />
}

export default function App() {
  return (
    <div className="flex min-h-screen flex-col bg-white text-ink">
      <header className="border-b border-slate-200">
        <nav className="mx-auto flex max-w-5xl items-center justify-between px-4 py-3">
          <div className="flex items-center gap-6">
            <Link to="/" className="text-lg font-extrabold tracking-tight">
              Driftline
            </Link>
            <PrimaryLinks />
          </div>
          <UserMenu />
        </nav>
      </header>
      <main className="mx-auto w-full max-w-5xl flex-1 px-4 py-8">
        <Routes>
          <Route path="/" element={<HomePage />} />
          <Route path="/how-it-works" element={<HowItWorksPage />} />
          <Route path="/about" element={<AboutPage />} />
          <Route path="/login" element={<LoginPage />} />
          <Route element={<RequireLogin />}>
            <Route path="/account" element={<AccountPage />} />
            <Route path="/projects" element={<ProjectsPage />} />
            <Route path="/projects/:projectId" element={<ProjectPage />} />
          </Route>
        </Routes>
      </main>
      <footer className="border-t border-slate-200">
        <div className="mx-auto flex max-w-5xl flex-wrap items-center gap-x-6 gap-y-2 px-4 py-6 text-sm text-quiet">
          <span>Driftline watches the APIs you depend on.</span>
          <Link to="/how-it-works" className="hover:text-ink">
            How it works
          </Link>
          <Link to="/about" className="hover:text-ink">
            About
          </Link>
        </div>
      </footer>
    </div>
  )
}
