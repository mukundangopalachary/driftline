/**
 * The one picture on the landing page: an alert written like a diff. Everything in it is an example, and says so.
 * It shows the join the product exists for: what the vendor changed, and where your code uses it.
 */
export default function ExampleAlert() {
  return (
    <figure
      aria-label="Example alert"
      className="overflow-hidden rounded-lg border border-slate-300 bg-white shadow-sm"
    >
      <div className="border-b border-slate-200 bg-paper px-4 py-2.5 text-sm">
        <span className="font-semibold">Stripe</span> removes a field you read.{' '}
        <span className="text-quiet">Deadline 1 March.</span>
      </div>
      <pre className="overflow-x-auto px-0 py-3 font-mono text-[13px] leading-6">
        <code>
          <span className="block px-4 text-quiet">GET /v1/customers/:id</span>
          <span className="block bg-removed-bg px-4 text-removed">- response.rate</span>
          <span className="block bg-added-bg px-4 text-added">+ response.pricing.rate</span>
        </code>
      </pre>
      <dl className="space-y-2 border-t border-slate-200 px-4 py-3 text-sm">
        <div className="flex flex-wrap gap-x-3">
          <dt className="w-32 shrink-0 text-quiet">Found in your code</dt>
          <dd className="rounded bg-yours-bg px-1.5 font-mono text-[13px] text-yours">
            acme/shop src/billing.ts:12
          </dd>
        </div>
        <div className="flex flex-wrap gap-x-3">
          <dt className="w-32 shrink-0 text-quiet">Seen in traffic</dt>
          <dd>1,204 calls in the last 30 days</dd>
        </div>
        <div className="flex flex-wrap gap-x-3">
          <dt className="w-32 shrink-0 text-quiet">Source</dt>
          <dd className="font-mono text-[13px]">the vendor&rsquo;s own changelog, quoted</dd>
        </div>
      </dl>
      <figcaption className="border-t border-slate-200 px-4 py-2 text-xs text-quiet">
        An example. Names, numbers and dates are made up.
      </figcaption>
    </figure>
  )
}
