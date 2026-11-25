import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'
import type { AlertGroup, AlertSettings } from './api.ts'

const fetchMock = vi.fn<typeof fetch>()
const me = {
  id: 'u1',
  githubLogin: 'octocat',
  name: null,
  avatarUrl: null,
  email: 'o@example.test',
  plan: 'free',
}
const project = { id: 'p1', name: 'Billing', createdAt: '2026-11-20T00:00:00Z', declaredCount: 1 }
const usage = [
  { id: 'u1', vendorId: 'v1', vendorSlug: 'stripe', vendorName: 'Stripe', apiVersion: null },
]

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

const inDays = (n: number) => new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10)

const group = (over: Partial<AlertGroup>): AlertGroup => ({
  key: 'k1',
  vendorId: 'v1',
  vendorName: 'Stripe',
  changeType: 'breaking',
  severity: 'high',
  count: 2,
  effectiveDate: null,
  detectedOn: '2026-11-22',
  acknowledged: false,
  snoozedUntil: null,
  muted: false,
  alertIds: ['a1', 'a2'],
  items: [],
  hiddenItems: 0,
  inCode: 0,
  inTraffic: 0,
  trafficCalls: 0,
  ...over,
})

const settings: AlertSettings = {
  alertMode: null,
  effectiveMode: 'digest',
  allowedModes: ['digest', 'high_immediate'],
  slackConfigured: false,
  slackHint: null,
  alertEmail: 'o@example.test',
  mutedVendorIds: [],
}

function renderProject(routes: (url: string, init?: RequestInit) => Response | undefined) {
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    const routed = routes(url, init)
    if (routed) return routed
    if (url === '/api/auth/me') return json(me)
    if (url === '/api/vendors') return json([])
    if (url === '/api/projects/p1') return json(project)
    if (url === '/api/projects/p1/usage') return json(usage)
    return new Response(null, { status: 404 })
  })
  vi.stubGlobal('fetch', fetchMock)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/projects/p1']}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

describe('alerts panel', () => {
  it('shows groups and deadlines, and acknowledges a group', async () => {
    let acknowledged: unknown = null
    renderProject((url, init) => {
      if (url.startsWith('/api/projects/p1/alerts?'))
        return json({
          plan: 'free',
          perEndpoint: false,
          groups: [
            group({}),
            group({
              key: 'k2',
              changeType: 'deprecation',
              severity: 'medium',
              count: 1,
              effectiveDate: inDays(3),
            }),
          ],
        })
      if (url === '/api/projects/p1/alerts/acknowledge' && init?.method === 'POST') {
        acknowledged = JSON.parse(String(init.body))
        return json({ updated: 2 })
      }
      if (url === '/api/projects/p1/alert-settings') return json(settings)
      return undefined
    })

    expect(await screen.findByText('Breaking: 2 changes')).toBeInTheDocument()
    expect(screen.getByText('Upcoming deadlines').parentElement).toHaveTextContent(
      `Stripe: 1 deprecation change, ${inDays(3)}, in 3 days`,
    )
    expect(
      screen.getByText('Premium lists every affected endpoint for each change.'),
    ).toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: 'Acknowledge Stripe Breaking' }))
    await vi.waitFor(() => expect(acknowledged).toEqual({ alertIds: ['a1', 'a2'] }))
  })

  it('lets premium users open the endpoint list', async () => {
    renderProject((url) => {
      if (url.startsWith('/api/projects/p1/alerts?'))
        return json({
          plan: 'premium',
          perEndpoint: true,
          groups: [
            group({
              count: 1,
              items: [
                {
                  alertId: 'a1',
                  severity: 'high',
                  summary: 'GET /v1/customers: response field `rate` removed',
                  endpoints: 'GET /v1/customers (response.rate)',
                  sourceUrl: 'https://example.test/spec.json#/x',
                  sourceQuote: '"rate": {}',
                  quoteTruncated: false,
                  inCode: true,
                  locations: ['octo/shop src/billing.ts:12'],
                  trafficCalls: 0,
                },
              ],
              inCode: 1,
            }),
          ],
        })
      if (url === '/api/projects/p1/alert-settings') return json(settings)
      return undefined
    })

    await userEvent.click(await screen.findByRole('button', { name: 'Show endpoints' }))
    expect(screen.getByText('GET /v1/customers: response field `rate` removed')).toBeInTheDocument()
    expect(screen.getByText('in your code')).toBeInTheDocument()
    expect(screen.getByText('octo/shop src/billing.ts:12')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Source' })).toHaveAttribute(
      'href',
      'https://example.test/spec.json#/x',
    )
  })
})

describe('seen in traffic', () => {
  it('labels a group with how often the app called what changed', async () => {
    renderProject((url) => {
      if (url.startsWith('/api/projects/p1/alerts?'))
        return json({
          plan: 'free',
          perEndpoint: false,
          groups: [group({ count: 1, inTraffic: 1, trafficCalls: 1234 })],
        })
      if (url === '/api/projects/p1/alert-settings') return json(settings)
      return undefined
    })
    expect(
      await screen.findByText('seen in your traffic: 1,234 calls in 30 days'),
    ).toBeInTheDocument()
  })
})

describe('runtime usage panel', () => {
  it('lists endpoints seen with calls, errors and the vendor deprecation notice', async () => {
    renderProject((url) => {
      if (url === '/api/projects/p1/runtime-usage')
        return json([
          {
            vendorSlug: 'stripe',
            vendorName: 'Stripe',
            method: 'GET',
            path: '/v1/customers/:id',
            apiVersion: null,
            calls: 12,
            errors: 3,
            lastSeen: '2026-11-25T10:00:00Z',
            deprecation: null,
            sunset: 'Wed, 01 Jul 2026 00:00:00 GMT',
          },
        ])
      if (url.startsWith('/api/projects/p1/alerts?'))
        return json({ plan: 'free', perEndpoint: false, groups: [] })
      return undefined
    })
    const list = await screen.findByRole('list', { name: 'Runtime usage' })
    expect(list).toHaveTextContent('GET /v1/customers/:id')
    expect(list).toHaveTextContent('12 calls')
    expect(list).toHaveTextContent('3 errors')
    expect(list).toHaveTextContent('deprecated, sunset Wed, 01 Jul 2026')
  })

  it('says how to start when nothing was seen', async () => {
    renderProject((url) => {
      if (url === '/api/projects/p1/runtime-usage') return json([])
      if (url.startsWith('/api/projects/p1/alerts?'))
        return json({ plan: 'free', perEndpoint: false, groups: [] })
      return undefined
    })
    expect(await screen.findByText(/Add the Driftline library/)).toBeInTheDocument()
  })
})

describe('alert settings', () => {
  it('changes the mode, connects Slack and mutes a vendor', async () => {
    const calls: { url: string; method?: string; body?: unknown }[] = []
    let current = settings
    renderProject((url, init) => {
      if (url.startsWith('/api/projects/p1/alerts?'))
        return json({ plan: 'free', perEndpoint: false, groups: [] })
      if (
        url.startsWith('/api/projects/p1/alert-settings') ||
        url.startsWith('/api/projects/p1/mutes')
      ) {
        if (init?.method && init.method !== 'GET') {
          calls.push({
            url,
            method: init.method,
            body: init.body ? JSON.parse(String(init.body)) : undefined,
          })
          if (url.endsWith('/slack')) {
            const ok = String(
              (JSON.parse(String(init.body)) as { webhookUrl: string }).webhookUrl,
            ).startsWith('https://hooks.slack.com/')
            if (!ok) return json({ message: 'bad' }, 400)
            current = { ...current, slackConfigured: true, slackHint: '…ABCD' }
          }
          if (url.endsWith('/mode')) current = { ...current, alertMode: 'high_immediate' }
          if (url.includes('/mutes/')) current = { ...current, mutedVendorIds: ['v1'] }
        }
        return json(current)
      }
      return undefined
    })

    const mode = await screen.findByLabelText('When to send')
    expect(
      within(mode)
        .getAllByRole('option')
        .map((o) => o.textContent),
    ).toEqual([
      'Plan default (daily digest)',
      'Daily digest',
      'High severity at once, the rest in the daily digest',
    ])
    expect(screen.getByText('Every change at once needs premium.')).toBeInTheDocument()
    await userEvent.selectOptions(mode, 'high_immediate')
    await vi.waitFor(() =>
      expect(calls[0]).toEqual({
        url: '/api/projects/p1/alert-settings/mode',
        method: 'PUT',
        body: { alertMode: 'high_immediate' },
      }),
    )

    await userEvent.type(
      screen.getByLabelText('Slack incoming webhook'),
      'https://evil.example.test',
    )
    await userEvent.click(screen.getByRole('button', { name: 'Connect' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Use a Slack incoming webhook URL')
    await userEvent.clear(screen.getByLabelText('Slack incoming webhook'))
    await userEvent.type(
      screen.getByLabelText('Slack incoming webhook'),
      'https://hooks.slack.com/services/x',
    )
    await userEvent.click(screen.getByRole('button', { name: 'Connect' }))
    expect(await screen.findByText(/Connected \(…ABCD\)/)).toBeInTheDocument()

    await userEvent.click(screen.getByRole('checkbox', { name: 'Stripe' }))
    await vi.waitFor(() => expect(screen.getByRole('checkbox', { name: 'Stripe' })).toBeChecked())
    expect(calls.at(-1)).toMatchObject({ url: '/api/projects/p1/mutes/v1', method: 'PUT' })
  })
})
