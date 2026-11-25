import { afterEach, describe, expect, it, vi } from 'vitest'
import { observe } from './index.js'
import { cleanPath } from './clean.js'

const realFetch = globalThis.fetch
afterEach(() => {
  globalThis.fetch = realFetch
})

type Sent = { url: string; auth: string | null; body: any }

/** Stands in for the network: vendor calls answer from `vendor`, Driftline batches are recorded and answered with `ingestStatus`. */
function fakeNetwork(opts: { vendor?: (url: string) => Response; ingestStatus?: () => number } = {}) {
  const sent: Sent[] = []
  globalThis.fetch = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input instanceof URL ? input.href : input instanceof Request ? input.url : input)
    if (url.includes('/api/ingest/')) {
      sent.push({ url, auth: new Headers(init?.headers).get('authorization'), body: JSON.parse(String(init?.body)) })
      return new Response('{}', { status: opts.ingestStatus?.() ?? 202 })
    }
    return opts.vendor ? opts.vendor(url) : new Response('{}', { status: 200 })
  }) as typeof fetch
  return sent
}

describe('path cleaning', () => {
  it('drops queries and replaces id-like segments, keeping versions', () => {
    expect(cleanPath('/v1/customers/cus_Nq81x?expand=x')).toBe('/v1/customers/:id')
    expect(cleanPath('/repos/octo/shop/issues/12')).toBe('/repos/octo/shop/issues/:id')
    expect(cleanPath('/v1beta/models/gemini-2.5-flash:generateContent')).toBe('/v1beta/models/:id:generateContent')
    expect(cleanPath('/v1alpha/files/abc123')).toBe('/v1alpha/files/:id')
    expect(cleanPath('/v1/things/x:not-an-action9')).toBe('/v1/things/:id')
    expect(cleanPath('/v1/chat/completions')).toBe('/v1/chat/completions')
  })
})

describe('observe', () => {
  it('counts vendor calls and sends counts only, with the key', async () => {
    const sent = fakeNetwork({ vendor: () => new Response('secret body', { status: 200, headers: { Sunset: 'Sat, 01 Aug 2026 00:00:00 GMT', 'X-Other': 'no' } }) })
    const o = observe({ apiKey: 'dlk_test', endpoint: 'https://driftline.test' })
    await fetch('https://api.stripe.com/v1/customers/cus_123?email=a@b.c', { method: 'GET', headers: { authorization: 'Bearer sk_live_x', 'Stripe-Version': '2024-06-20' } })
    await fetch('https://api.stripe.com/v1/customers/cus_456')
    await fetch('https://example.com/not-a-vendor')
    await o.flush()
    expect(sent).toHaveLength(1)
    expect(sent[0]!.auth).toBe('Bearer dlk_test')
    const batch = sent[0]!.body
    expect(Object.keys(batch).sort()).toEqual(['batchId', 'counters', 'windowStart'])
    expect(batch.counters).toHaveLength(2) // two stripe calls differ by API version header; the other host is not counted
    const withVersion = batch.counters.find((c: any) => c.apiVersion === '2024-06-20')
    expect(withVersion).toMatchObject({ vendor: 'stripe', method: 'GET', path: '/v1/customers/:id', statusClass: '2xx', count: 1, sunset: 'Sat, 01 Aug 2026 00:00:00 GMT' })
    const serialized = JSON.stringify(batch)
    for (const secret of ['sk_live_x', 'a@b.c', 'secret body', 'cus_123', 'example.com', 'api.stripe.com']) expect(serialized).not.toContain(secret)
    await o.stop()
  })

  it('counts failed calls as errors and still throws the app its error', async () => {
    const sent = fakeNetwork({ vendor: () => { throw new TypeError('network down') } })
    const o = observe({ apiKey: 'dlk_test', endpoint: 'https://driftline.test' })
    await expect(fetch('https://api.openai.com/v1/responses', { method: 'POST' })).rejects.toThrow('network down')
    await o.flush()
    expect(sent[0]!.body.counters[0]).toMatchObject({ vendor: 'openai', method: 'POST', path: '/v1/responses', statusClass: 'error' })
    await o.stop()
  })

  it('resends the same batch id after a server error, and never throws when Driftline is down', async () => {
    let status = 503
    const sent = fakeNetwork({ ingestStatus: () => status })
    const o = observe({ apiKey: 'dlk_test', endpoint: 'https://driftline.test' })
    await fetch('https://api.github.com/user')
    await o.flush()
    status = 202
    await o.flush()
    expect(sent).toHaveLength(2)
    expect(sent[1]!.body.batchId).toBe(sent[0]!.body.batchId)
    expect(o.stats().sent).toBe(1)
    expect(o.stats().failedSends).toBe(1)
    await o.stop()
  })

  it('drops a batch the server refuses for good instead of retrying forever', async () => {
    const sent = fakeNetwork({ ingestStatus: () => 401 })
    const o = observe({ apiKey: 'dlk_bad', endpoint: 'https://driftline.test' })
    await fetch('https://api.github.com/user')
    await o.flush()
    await o.flush()
    expect(sent).toHaveLength(1)
    expect(o.stats().droppedBatches).toBe(1)
    await o.stop()
  })

  it('restores fetch on stop', async () => {
    fakeNetwork()
    const before = globalThis.fetch
    const o = observe({ apiKey: 'dlk_test', endpoint: 'https://driftline.test' })
    expect(globalThis.fetch).not.toBe(before)
    await o.stop()
    expect(globalThis.fetch).toBe(before)
  })
})
