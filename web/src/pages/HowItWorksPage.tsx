import { Link } from 'react-router'

export default function HowItWorksPage() {
  return (
    <article className="max-w-3xl space-y-12 pb-8">
      <header>
        <h1 className="text-4xl font-extrabold tracking-tight">How Driftline works</h1>
        <p className="mt-4 text-lg leading-relaxed text-quiet">
          Driftline answers one question: does this vendor change affect the calls we make? That takes two
          kinds of knowledge, joined together.
        </p>
      </header>

      <section aria-labelledby="changed">
        <h2 id="changed" className="text-2xl font-bold tracking-tight">
          What changed at the vendor
        </h2>
        <p className="mt-3 leading-relaxed text-quiet">
          For each vendor, Driftline fetches the published OpenAPI spec (or Google&rsquo;s discovery
          document for Gemini) and compares it to the previous one. Removed endpoints, removed or
          renamed fields, new required inputs and changed types are classified as breaking,
          deprecations, additions or documentation changes. Where a vendor only publishes a changelog,
          an AI model reads the new entries and proposes the changes. Those are checked against rules
          and held for a person to review when there is doubt.
        </p>
        <p className="mt-3 leading-relaxed text-quiet">
          Every change keeps the vendor&rsquo;s own text and a link to where it came from.
        </p>
      </section>

      <section aria-labelledby="used">
        <h2 id="used" className="text-2xl font-bold tracking-tight">
          What your project uses
        </h2>
        <p className="mt-3 leading-relaxed text-quiet">
          Driftline can learn this three ways. Use one or all of them. Each is more exact than the last,
          and each alert says which one it came from.
        </p>
        <dl className="mt-6 space-y-6">
          <div>
            <dt className="font-semibold">Declared</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              You list the vendors and API versions a project uses. Nothing to install. You are alerted
              about changes to that vendor.
            </dd>
          </div>
          <div>
            <dt className="font-semibold">Found in your code</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              Install the Driftline GitHub App on a repository. Driftline reads the TypeScript code
              each time you push, finds the SDK methods, URLs and model names you call, and shows the
              file and line. Snippets are shown with secrets masked. The App can be removed at any time,
              and the code archive is not kept after a scan.
            </dd>
          </div>
          <div>
            <dt className="font-semibold">Seen in traffic</dt>
            <dd className="mt-1 leading-relaxed text-quiet">
              Add a small library to your app with a project API key. It counts which endpoints your
              app calls and sends the counts once a minute: vendor, method, the vendor&rsquo;s own path
              (for example <code className="font-mono text-[13px]">/v1/customers/:id</code>), status
              class and any deprecation notice the vendor sends back. It never sends bodies, query
              strings, tokens, hostnames or real ids. Alerts show how often your app called what
              changed.
            </dd>
          </div>
        </dl>
      </section>

      <section aria-labelledby="alerts">
        <h2 id="alerts" className="text-2xl font-bold tracking-tight">
          When you hear about it
        </h2>
        <p className="mt-3 leading-relaxed text-quiet">
          A change only alerts you if it matches what you use, and only changes found after you added
          the vendor count. Free accounts get a daily digest grouped by vendor and change type, with
          reminders as a deadline gets close. Premium accounts also see each endpoint and can get high
          severity alerts at once. You can acknowledge, snooze or mute a vendor, and send alerts to email
          or a Slack channel.
        </p>
      </section>

      <section aria-labelledby="not">
        <h2 id="not" className="text-2xl font-bold tracking-tight">
          What it is not
        </h2>
        <ul className="mt-3 list-disc space-y-1 pl-5 leading-relaxed text-quiet">
          <li>Not an uptime or latency monitor.</li>
          <li>Not a proxy in the path of your requests.</li>
          <li>Not a security vulnerability scanner.</li>
          <li>Not a replacement for reading the docs on a major migration.</li>
          <li>It does not change your code.</li>
        </ul>
      </section>

      <p>
        <Link to="/login" className="rounded-md bg-ink px-5 py-2.5 text-sm font-semibold text-white hover:bg-slate-700">
          Sign in with GitHub
        </Link>
      </p>
    </article>
  )
}
