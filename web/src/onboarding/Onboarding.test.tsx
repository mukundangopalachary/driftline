import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'

const fetchMock = vi.fn<typeof fetch>()
const me = { id: 'u1', githubLogin: 'octo', name: null, avatarUrl: null, email: null, plan: 'free' }
const project = { id: 'p1', name: 'Shop', createdAt: '', declaredCount: 0 }
const json = (body: unknown) =>
  new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })

const settings = (over: object) => ({
  alertMode: null,
  effectiveMode: 'digest',
  allowedModes: ['digest'],
  slackConfigured: false,
  slackHint: null,
  alertEmail: null,
  mutedVendorIds: [],
  ...over,
})

function renderProject(opts: { usage?: unknown[]; settings?: object; github?: boolean }) {
  fetchMock.mockImplementation(async (input) => {
    const url = String(input)
    if (url === '/api/auth/me') return json(me)
    if (url === '/api/projects/p1') return json(project)
    if (url === '/api/projects/p1/usage') return json(opts.usage ?? [])
    if (url === '/api/github/status') return json({ configured: opts.github ?? false })
    if (url === '/api/projects/p1/alert-settings') return json(settings(opts.settings ?? {}))
    return json([])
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

describe('setup checklist', () => {
  it('guides a new project through usage and alert delivery, with the beta limits stated', async () => {
    renderProject({ github: true })
    const guide = await screen.findByRole('complementary', { name: 'Get started' })
    expect(guide).toHaveTextContent('Tell Driftline which APIs you use')
    expect(guide).toHaveTextContent('Choose where alerts go')
    expect(guide).toHaveTextContent('organizations are not supported yet')
    expect(guide).toHaveTextContent('Email alerts are limited during the beta')
  })

  it('leaves out the repository step when GitHub is not set up', async () => {
    renderProject({ github: false })
    const guide = await screen.findByRole('complementary', { name: 'Get started' })
    expect(guide).not.toHaveTextContent('Connect a repository')
  })

  it('disappears once usage is known and alerts have somewhere to go', async () => {
    renderProject({
      usage: [{ id: 'd1', vendorId: 'v1', vendorName: 'Stripe', vendorSlug: 'stripe', apiVersion: null }],
      settings: { slackConfigured: true },
    })
    await screen.findByRole('heading', { name: 'Alert settings' })
    expect(screen.queryByRole('complementary', { name: 'Get started' })).toBeNull()
  })
})
