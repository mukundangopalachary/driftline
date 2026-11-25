import { safeText, statusClass } from './clean.js'
import { pathFor } from './route.js'
import { vendorFor } from './vendors.js'

/**
 * Driftline runtime observation (decisions/0034). Wraps `fetch`, counts calls to a few vendor APIs, and once a
 * minute sends the counts to Driftline. It sends: vendor, method, path with ids replaced, status class, the API
 * version header you set, and the response's Deprecation and Sunset headers. It never sends bodies, query
 * strings, other headers, hostnames or tokens, and it never throws into your code.
 */

export type Options = {
  /** A project API key (`dlk_...`) from the project page. */
  apiKey: string
  /** Where to send batches. Default: Driftline's hosted API. */
  endpoint?: string
  /** Milliseconds between sends. Default 60000. */
  flushIntervalMs?: number
}

type Counter = {
  vendor: string
  method: string
  path: string
  statusClass: string
  apiVersion: string | null
  count: number
  deprecation: string | null
  sunset: string | null
}

type Batch = { batchId: string; windowStart: string; counters: Counter[] }

export type Observer = {
  /** Send what is counted so far, then stop watching and restore `fetch`. */
  stop(): Promise<void>
  /** Send what is counted so far now. */
  flush(): Promise<void>
  /** Counts of things the library could not do, for your own logs. */
  stats(): { sent: number; failedSends: number; droppedBatches: number }
}

const DEFAULT_ENDPOINT = 'https://api.driftline.dev'
const PATH = '/api/ingest/v1/batches'
const MAX_PENDING = 20
const MAX_COUNTERS = 500

export function observe(options: Options): Observer {
  const endpoint = (options.endpoint ?? DEFAULT_ENDPOINT).replace(/\/+$/, '')
  const originalFetch = globalThis.fetch
  const stats = { sent: 0, failedSends: 0, droppedBatches: 0 }
  let counters = new Map<string, Counter>()
  let windowStart = new Date()
  const pending: Batch[] = []
  let stopped = false
  let sending: Promise<void> | null = null

  function record(vendorSlug: string, method: string, url: URL, status: number | null, request: Headers, response: Headers | null, versionHeader: string | null) {
    try {
      const entry: Counter = {
        vendor: vendorSlug,
        method,
        path: pathFor(vendorSlug, url.pathname),
        statusClass: status === null ? 'error' : statusClass(status),
        apiVersion: versionHeader ? safeText(request.get(versionHeader)) : null,
        count: 1,
        deprecation: safeText(response?.get('deprecation')),
        sunset: safeText(response?.get('sunset')),
      }
      const key = [entry.vendor, entry.method, entry.path, entry.statusClass, entry.apiVersion].join('\u0000')
      const existing = counters.get(key)
      if (existing) {
        existing.count += 1
        existing.deprecation = entry.deprecation ?? existing.deprecation
        existing.sunset = entry.sunset ?? existing.sunset
      } else if (counters.size < MAX_COUNTERS) {
        counters.set(key, entry)
      }
    } catch {
      // Observation must never affect the app.
    }
  }

  const wrapped: typeof fetch = async (input, init) => {
    let target: { vendorSlug: string; method: string; url: URL; request: Headers; versionHeader: string | null } | null = null
    try {
      const req = input instanceof Request ? input : null
      const url = new URL(req ? req.url : String(input instanceof URL ? input.href : input))
      const vendor = vendorFor(url.hostname)
      if (vendor) {
        target = {
          vendorSlug: vendor.slug,
          method: (init?.method ?? req?.method ?? 'GET').toUpperCase(),
          url,
          request: new Headers(init?.headers ?? req?.headers),
          versionHeader: vendor.versionHeader,
        }
      }
    } catch {
      target = null
    }
    if (!target) return originalFetch(input, init)
    try {
      const response = await originalFetch(input, init)
      record(target.vendorSlug, target.method, target.url, response.status, target.request, response.headers, target.versionHeader)
      return response
    } catch (error) {
      record(target.vendorSlug, target.method, target.url, null, target.request, null, target.versionHeader)
      throw error
    }
  }

  function seal() {
    if (counters.size === 0) {
      windowStart = new Date()
      return
    }
    pending.push({ batchId: crypto.randomUUID(), windowStart: windowStart.toISOString(), counters: [...counters.values()] })
    counters = new Map()
    windowStart = new Date()
    while (pending.length > MAX_PENDING) {
      pending.shift()
      stats.droppedBatches += 1
    }
  }

  async function sendPending() {
    while (pending.length > 0) {
      const batch = pending[0]!
      try {
        const response = await originalFetch(endpoint + PATH, {
          method: 'POST',
          headers: { 'content-type': 'application/json', authorization: `Bearer ${options.apiKey}` },
          body: JSON.stringify(batch),
          signal: AbortSignal.timeout(10_000),
        })
        if (response.ok) {
          pending.shift()
          stats.sent += 1
        } else if (response.status === 429 || response.status >= 500) {
          stats.failedSends += 1
          return // same batch id is sent again next time
        } else {
          pending.shift() // the server refused this batch for good (bad key, bad shape): do not retry forever
          stats.failedSends += 1
          stats.droppedBatches += 1
        }
      } catch {
        stats.failedSends += 1
        return
      }
    }
  }

  function flush(): Promise<void> {
    seal()
    sending = (sending ?? Promise.resolve()).then(sendPending).catch(() => undefined)
    return sending
  }

  globalThis.fetch = wrapped
  const timer = setInterval(() => void flush(), options.flushIntervalMs ?? 60_000)
  timer.unref?.() // never keeps a process alive

  return {
    flush,
    stats: () => ({ ...stats }),
    async stop() {
      if (stopped) return
      stopped = true
      clearInterval(timer)
      if (globalThis.fetch === wrapped) globalThis.fetch = originalFetch
      await flush()
    },
  }
}

export { cleanPath } from './clean.js'
