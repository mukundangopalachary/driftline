import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'

const fetchMock = vi.fn<typeof fetch>()
const me = { id: 'u1', githubLogin: 'octo', name: null, avatarUrl: null, email: null, plan: 'free' }
const project = { id: 'p1', name: 'Shop', createdAt: '', declaredCount: 0 }
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

const scanned = {
  id: 'r1',
  owner: 'octo',
  name: 'shop',
  defaultBranch: 'main',
  appAccess: true,
  lastScan: {
    id: 's1',
    commitSha: 'abcdef1234567890abcdef1234567890abcdef12',
    status: 'succeeded',
    attempts: 1,
    filesScanned: 42,
    truncated: null,
    error: null,
    queuedAt: '',
    finishedAt: '',
    usageCount: 1,
  },
}

function renderAt(
  route: string,
  routes: (url: string, init?: RequestInit) => Response | undefined,
) {
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    const routed = routes(url, init)
    if (routed) return routed
    if (url === '/api/auth/me') return json(me)
    if (url === '/api/vendors') return json([])
    if (url === '/api/projects/p1') return json(project)
    if (url === '/api/projects') return json([project])
    return json([])
  })
  vi.stubGlobal('fetch', fetchMock)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[route]}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

describe('repositories panel', () => {
  it('shows scan results and the usage found with file and line', async () => {
    renderAt('/projects/p1', (url) => {
      if (url === '/api/github/status') return json({ configured: true })
      if (url === '/api/projects/p1/repositories') return json([scanned])
      if (url === '/api/projects/p1/repositories/r1/usage')
        return json([
          {
            vendorSlug: 'stripe',
            vendorName: 'Stripe',
            httpMethod: 'POST',
            path: '/v1/customers',
            file: 'src/billing.ts',
            line: 12,
            column: 9,
            kind: 'sdk',
            symbol: 'stripe.customers.create',
            model: null,
            snippet:
              "const stripe = new Stripe('sk_live_[masked]')\nawait stripe.customers.create({ email })",
          },
          {
            vendorSlug: 'gemini',
            vendorName: 'Google Gemini',
            httpMethod: null,
            path: null,
            file: 'supabase/functions/ai/index.ts',
            line: 1,
            column: 52,
            kind: 'model',
            symbol: 'gemini-2.5-flash',
            model: 'gemini-2.5-flash',
            snippet: null,
          },
        ])
      return undefined
    })
    expect(await screen.findByText(/Scanned: 1 usage in 42 files/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Show usage' }))
    expect(await screen.findByText('src/billing.ts:12')).toBeInTheDocument()
    expect(screen.getByText('POST /v1/customers')).toBeInTheDocument()
    expect(screen.getByText('gemini-2.5-flash')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Show code at src/billing.ts:12' }))
    expect(screen.getByText(/sk_live_\[masked\]/)).toBeInTheDocument()
  })

  it('shows who accessed the repository and when', async () => {
    renderAt('/projects/p1', (url) => {
      if (url === '/api/github/status') return json({ configured: true })
      if (url === '/api/projects/p1/repositories') return json([scanned])
      if (url === '/api/projects/p1/repositories/r1/activity')
        return json([
          { at: '2026-11-24T05:00:00Z', action: 'archive.downloaded', actorType: 'system', commitSha: 'a'.repeat(40) },
          { at: '2026-11-24T04:59:00Z', action: 'scan.requested', actorType: 'github', commitSha: 'a'.repeat(40) },
        ])
      return undefined
    })
    await userEvent.click(await screen.findByRole('button', { name: 'Show activity' }))
    expect(await screen.findByText('Code downloaded from GitHub')).toBeInTheDocument()
    expect(screen.getByText('by GitHub')).toBeInTheDocument()
  })

  it('after connecting GitHub, lists repositories to add and connects one', async () => {
    let connected: unknown = null
    renderAt('/projects/p1?github=connected', (url, init) => {
      if (url === '/api/github/status') return json({ configured: true })
      if (url === '/api/projects/p1/github/repositories')
        return json([
          { installationId: 1, owner: 'octo', name: 'shop', isPrivate: true, connected: false },
          { installationId: 1, owner: 'octo', name: 'blog', isPrivate: false, connected: true },
        ])
      if (url === '/api/projects/p1/repositories' && init?.method === 'POST') {
        connected = JSON.parse(String(init.body))
        return json(scanned, 201)
      }
      if (url === '/api/projects/p1/repositories') return json([])
      return undefined
    })
    await userEvent.click(await screen.findByRole('button', { name: 'Connect octo/shop' }))
    await vi.waitFor(() => expect(connected).toEqual({ owner: 'octo', name: 'shop' }))
    expect(screen.queryByRole('button', { name: 'Connect octo/blog' })).not.toBeInTheDocument()
  })

  it('says when the server has no GitHub App', async () => {
    renderAt('/projects/p1', (url) =>
      url === '/api/github/status' ? json({ configured: false }) : undefined,
    )
    expect(await screen.findByText(/not set up on this Driftline server/)).toBeInTheDocument()
  })

  it('shows why connecting GitHub failed', async () => {
    renderAt(
      '/projects?github_error=That%20installation%20belongs%20to%20another%20GitHub%20account',
      () => undefined,
    )
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Could not connect GitHub: That installation belongs to another GitHub account',
    )
  })
})
