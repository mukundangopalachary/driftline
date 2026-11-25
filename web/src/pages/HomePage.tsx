import { Link } from 'react-router'
import { useCurrentUser } from '../auth/useAuth.ts'
import ExampleAlert from '../marketing/ExampleAlert.tsx'
import DashboardPage from './DashboardPage.tsx'

const VENDORS = ['Stripe', 'OpenAI', 'GitHub', 'Gemini']

export default function HomePage() {
  const { data: user } = useCurrentUser()
  // Signed in: the home page is the user's own feed. Signed out: the public landing page.
  if (user) return <DashboardPage />
  return (
    <div className="space-y-24 pb-8">
      <section className="grid items-center gap-10 pt-4 md:grid-cols-[1.1fr_1fr]">
        <div>
          <h1 className="text-4xl font-extrabold leading-[1.05] tracking-tight text-ink sm:text-5xl">
            Find out which API changes break your code before they do.
          </h1>
          <p className="mt-5 max-w-prose text-lg leading-relaxed text-quiet">
            Vendors change their APIs all the time. Driftline reads their specs and changelogs, checks
            each change against the calls your project really makes, and tells you only when one of
            them is affected.
          </p>
          <div className="mt-7 flex flex-wrap items-center gap-x-6 gap-y-3">
            <Link
              to="/login"
              className="rounded-md bg-ink px-5 py-2.5 text-sm font-semibold text-white hover:bg-slate-700"
            >
              Sign in with GitHub
            </Link>
            <Link to="/how-it-works" className="text-sm font-medium text-yours underline underline-offset-4">
              See how it works
            </Link>
          </div>
          <p className="mt-5 text-sm text-quiet">
            Watching {VENDORS.slice(0, -1).join(', ')} and {VENDORS.at(-1)} today.
          </p>
        </div>
        <ExampleAlert />
      </section>

      <section aria-labelledby="steps">
        <h2 id="steps" className="text-2xl font-bold tracking-tight">
          Three steps, then it runs on its own
        </h2>
        <ol className="mt-8 grid gap-10 md:grid-cols-3">
          <li>
            <span className="font-mono text-sm text-quiet">1</span>
            <h3 className="mt-1 text-lg font-semibold">Tell it what you use</h3>
            <p className="mt-2 leading-relaxed text-quiet">
              Pick the vendors your project depends on. For more detail, connect a GitHub repository
              so Driftline finds the exact calls, or add a small library that counts the calls your app
              makes.
            </p>
          </li>
          <li>
            <span className="font-mono text-sm text-quiet">2</span>
            <h3 className="mt-1 text-lg font-semibold">It watches the vendors</h3>
            <p className="mt-2 leading-relaxed text-quiet">
              Driftline checks each vendor&rsquo;s published API spec and changelog on a schedule and
              compares each version to the last. Every change is classified, with its severity decided
              by fixed rules and the original text kept.
            </p>
          </li>
          <li>
            <span className="font-mono text-sm text-quiet">3</span>
            <h3 className="mt-1 text-lg font-semibold">You hear about what matters</h3>
            <p className="mt-2 leading-relaxed text-quiet">
              When a change touches something you use, you get an email or a Slack message with what
              changed, the deadline, where it is in your code, and a link to the vendor&rsquo;s own words.
            </p>
          </li>
        </ol>
      </section>

      <section aria-labelledby="trust" className="max-w-3xl">
        <h2 id="trust" className="text-2xl font-bold tracking-tight">
          Built so you can check it
        </h2>
        <dl className="mt-6 divide-y divide-slate-200">
          <div className="py-4">
            <dt className="font-semibold">Every alert links to the source</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              A summary is never the only evidence. Each one shows the vendor text it came from.
            </dd>
          </div>
          <div className="py-4">
            <dt className="font-semibold">Severity is a rule, not a guess</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              An AI model may help read a changelog, but whether a change is breaking is decided by
              code you can inspect. Changes it is unsure about wait for a human review.
            </dd>
          </div>
          <div className="py-4">
            <dt className="font-semibold">Your app sends counts, nothing else</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              The runtime library reports which endpoints were called and how many times. It never
              sends request or response bodies, query strings, tokens or hostnames.
            </dd>
          </div>
          <div className="py-4">
            <dt className="font-semibold">Every look at your repository is recorded</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              Repositories are read through a GitHub App you install and can remove at any time. Each
              download is logged, and you can see the log on the project page.
            </dd>
          </div>
          <div className="py-4">
            <dt className="font-semibold">Fewer alerts on purpose</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              An alert that does not touch your usage is not sent. Free accounts get a daily digest
              grouped by change type. Premium adds each endpoint and immediate alerts.
            </dd>
          </div>
        </dl>
      </section>

      <section className="max-w-3xl border-t border-slate-200 pt-10">
        <h2 className="text-2xl font-bold tracking-tight">Start with one project</h2>
        <p className="mt-2 leading-relaxed text-quiet">
          Sign in with GitHub, declare the APIs you use, and the first alert that touches them
          arrives by email.
        </p>
        <Link
          to="/login"
          className="mt-5 inline-block rounded-md bg-ink px-5 py-2.5 text-sm font-semibold text-white hover:bg-slate-700"
        >
          Sign in with GitHub
        </Link>
      </section>
    </div>
  )
}
