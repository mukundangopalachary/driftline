import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'
import type { AlertGroup } from '../alerts/api.ts'
import type { Home } from './api.ts'

const fetchMock = vi.fn<typeof fetch>()
const me = { id: 'u1', githubLogin: 'octo', name: 'Octo Cat', avatarUrl: null, email: null, plan: 'free' }
const json = (body: unknown) =>
  new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

const inDays = (n: number) => new Date(Date.now() + n * 86_400_000).toISOString().slice(0, 10)

const group = (over: Partial<AlertGroup>): AlertGroup => ({
  key: 'k',
  vendorId: 'v',
  vendorName: 'Stripe',
  changeType: 'breaking',
  severity: 'high',
  count: 2,
  effectiveDate: null,
  detectedOn: '2026-11-22',
  acknowledged: false,
  snoozedUntil: null,
  muted: false,
  alertIds: ['a1'],
  items: [],
  hiddenItems: 0,
  inCode: 0,
  inTraffic: 0,
  trafficCalls: 0,
  ...over,
})

function renderHome(home: Home) {
  fetchMock.mockImplementation(async (input) =>
    String(input) === '/api/home' ? json(home) : json(me),
  )
  vi.stubGlobal('fetch', fetchMock)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/']}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

const base: Home = {
  plan: 'free',
  perEndpoint: false,
  openAlerts: 0,
  inCode: 0,
  inTraffic: 0,
  due: [],
  feed: [],
  projects: [],
}
const line = { id: 'p1', name: 'Shop', declaredCount: 2, openAlerts: 2, repositories: 1, endpointsSeen: 0, apiKeys: 1 }

describe('signed-in home', () => {
  it('invites a new user to create a project', async () => {
    renderHome(base)
    expect(await screen.findByRole('heading', { name: 'Welcome, Octo Cat' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Create your first project' })).toHaveAttribute('href', '/projects')
  })

  it('shows the summary, deadlines, the alert feed across projects and a line per project', async () => {
    const soon = group({ key: 'due', vendorName: 'GitHub', changeType: 'deprecation', severity: 'medium', count: 1, effectiveDate: inDays(3) })
    const traffic = group({ inTraffic: 2, trafficCalls: 1234, inCode: 1 })
    renderHome({
      ...base,
      openAlerts: 3,
      inCode: 1,
      inTraffic: 2,
      due: [{ projectId: 'p1', projectName: 'Shop', group: soon }],
      feed: [
        { projectId: 'p1', projectName: 'Shop', group: traffic },
        { projectId: 'p1', projectName: 'Shop', group: soon },
      ],
      projects: [line],
    })

    const summary = await screen.findByLabelText('Summary')
    expect(within(summary).getByText('open alerts')).toBeInTheDocument()
    expect(within(summary).getByText('3')).toBeInTheDocument()

    const due = screen.getByRole('list', { name: 'Deadlines' })
    expect(due).toHaveTextContent('GitHub')
    expect(due).toHaveTextContent('in 3 days')

    const feed = screen.getByRole('list', { name: 'Alerts' })
    expect(feed).toHaveTextContent('seen in your traffic: 1,234 calls in 30 days')
    expect(feed).toHaveTextContent('1 in your code')
    expect(within(feed).getAllByRole('link', { name: 'Shop' })[0]).toHaveAttribute('href', '/projects/p1')
    expect(screen.getByText(/Free accounts see alerts grouped by type/)).toBeInTheDocument()

    const projects = screen.getByRole('list', { name: 'Projects' })
    expect(projects).toHaveTextContent('2 alerts · 2 declared · 1 repository · waiting for traffic')
  })

  it('says so when nothing affects the user', async () => {
    renderHome({ ...base, projects: [{ ...line, openAlerts: 0, apiKeys: 0 }] })
    expect(await screen.findByText(/Nothing affects you right now/)).toBeInTheDocument()
  })
})
