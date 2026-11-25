/** Hosts the library recognises (the same four vendors Driftline watches, decisions/0018, 0029). */
export type Vendor = { slug: string; host: string; versionHeader: string | null }

export const VENDORS: readonly Vendor[] = [
  { slug: 'stripe', host: 'api.stripe.com', versionHeader: 'stripe-version' },
  { slug: 'openai', host: 'api.openai.com', versionHeader: null },
  { slug: 'github', host: 'api.github.com', versionHeader: 'x-github-api-version' },
  { slug: 'gemini', host: 'generativelanguage.googleapis.com', versionHeader: null },
]

export function vendorFor(hostname: string): Vendor | undefined {
  return VENDORS.find((v) => v.host === hostname.toLowerCase())
}
