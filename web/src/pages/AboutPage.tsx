import { Link } from 'react-router'

export default function AboutPage() {
  return (
    <article className="max-w-3xl space-y-10 pb-8">
      <header>
        <h1 className="text-4xl font-extrabold tracking-tight">About Driftline</h1>
        <p className="mt-4 text-lg leading-relaxed text-quiet">
          Every product depends on APIs it does not control: payments, messaging, sign-in, AI. Those
          APIs change, and teams usually find out when production breaks, when someone happens to read a
          changelog, or when a deadline nobody tracked arrives.
        </p>
      </header>

      <section>
        <h2 className="text-2xl font-bold tracking-tight">What Driftline is for</h2>
        <p className="mt-3 leading-relaxed text-quiet">
          Change feeds already exist, and most of what they say does not matter to you. Driftline joins
          two things: what changed at the vendor, and what your project actually calls. You get the
          change that touches your code, with the deadline and the vendor&rsquo;s own words, and you are
          not told about the rest.
        </p>
      </section>

      <section>
        <h2 className="text-2xl font-bold tracking-tight">Who it is for</h2>
        <p className="mt-3 leading-relaxed text-quiet">
          Small and mid-size engineering teams, agencies and solo developers who depend on several
          third-party APIs and have nobody whose job is watching them. It is not aimed at large vendor-risk
          programs, and it does not watch your own internal APIs.
        </p>
      </section>

      <section>
        <h2 className="text-2xl font-bold tracking-tight">Where it stands</h2>
        <p className="mt-3 leading-relaxed text-quiet">
          Driftline is early. It watches Stripe, OpenAI, GitHub and Gemini, and finds usage in TypeScript
          code. More vendors and languages come after these work well. The aim is a short list of alerts
          you trust, so a wrong alert is treated as a bug.
        </p>
      </section>

      <p>
        <Link to="/how-it-works" className="font-medium text-yours underline underline-offset-4">
          How it works
        </Link>
      </p>
    </article>
  )
}
