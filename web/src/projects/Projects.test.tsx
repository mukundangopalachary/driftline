import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'

const fetchMock = vi.fn<typeof fetch>()
const me = { id: 'u1', githubLogin: 'octocat', name: 'Octo Cat', avatarUrl: null }
const stripe = { id: 'v1', slug: 'stripe', name: 'Stripe', versionHint: '2024-09-30.acacia' }
const github = { id: 'v2', slug: 'github', name: 'GitHub', versionHint: '2022-11-28' }

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

function renderApp(route: string) {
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

describe('projects list', () => {
  it('shows projects with declared counts and creates a new one', async () => {
    let projects = [
      { id: 'p1', name: 'Billing', createdAt: '2026-11-20T00:00:00Z', declaredCount: 2 },
    ]
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/projects' && init?.method === 'POST') {
        const created = {
          id: 'p2',
          name: JSON.parse(String(init.body)).name,
          createdAt: '',
          declaredCount: 0,
        }
        projects = [created, ...projects]
        return json(created, 201)
      }
      if (url === '/api/projects') return json(projects)
      return new Response(null, { status: 404 })
    })
    renderApp('/projects')

    expect(await screen.findByRole('link', { name: 'Billing' })).toHaveAttribute(
      'href',
      '/projects/p1',
    )
    expect(screen.getByText('2 declared APIs')).toBeInTheDocument()

    await userEvent.type(screen.getByLabelText('Project name'), 'Checkout')
    await userEvent.click(screen.getByRole('button', { name: 'Create project' }))

    expect(await screen.findByRole('link', { name: 'Checkout' })).toBeInTheDocument()
    const post = fetchMock.mock.calls.find((c) => c[1]?.method === 'POST')
    expect(JSON.parse(String(post?.[1]?.body))).toEqual({ name: 'Checkout' })
  })

  it('opens a new project with its first API key shown once', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/projects' && init?.method === 'POST')
        return json(
          { id: 'p2', name: 'Checkout', createdAt: '', declaredCount: 0, apiKey: 'dlk_firstkeyvalue' },
          201,
        )
      if (url === '/api/projects/p2')
        return json({ id: 'p2', name: 'Checkout', createdAt: '', declaredCount: 0 })
      if (url === '/api/projects/p2/api-keys')
        return json([
          { id: 'k1', name: 'default', keyPrefix: 'dlk_firs', createdAt: '2026-11-25T00:00:00Z', lastUsedAt: null, revokedAt: null },
        ])
      if (url === '/api/projects') return json([])
      return json([])
    })
    renderApp('/projects')

    await userEvent.type(await screen.findByLabelText('Project name'), 'Checkout')
    await userEvent.click(screen.getByRole('button', { name: 'Create project' }))

    expect(await screen.findByLabelText('New API key')).toHaveTextContent('dlk_firstkeyvalue')
    expect(screen.getByText(/will not be shown again/)).toBeInTheDocument()
  })

  it('rejects an empty name without calling the API', async () => {
    fetchMock.mockImplementation(async (input) =>
      String(input) === '/api/auth/me' ? json(me) : json([]),
    )
    renderApp('/projects')

    await userEvent.click(await screen.findByRole('button', { name: 'Create project' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Enter a name')
    expect(fetchMock.mock.calls.some((c) => c[1]?.method === 'POST')).toBe(false)
  })

  it('explains the 3 project limit', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/projects' && init?.method === 'POST') return json({}, 422)
      return json([])
    })
    renderApp('/projects')

    await userEvent.type(await screen.findByLabelText('Project name'), 'Fourth')
    await userEvent.click(screen.getByRole('button', { name: 'Create project' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('at most 3 projects')
  })

  it('explains a duplicate name', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/projects' && init?.method === 'POST') return json({ message: 'dup' }, 409)
      return json([])
    })
    renderApp('/projects')

    await userEvent.type(await screen.findByLabelText('Project name'), 'Billing')
    await userEvent.click(screen.getByRole('button', { name: 'Create project' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('already have a project')
  })
})

describe('declare dependencies', () => {
  const project = { id: 'p1', name: 'Billing', createdAt: '', declaredCount: 0 }

  it('declares a vendor with a version and lists it, then removes it', async () => {
    let usage: unknown[] = []
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/vendors') return json([github, stripe])
      if (url === '/api/projects/p1') return json(project)
      if (url === '/api/projects/p1/usage' && init?.method === 'POST') {
        const body = JSON.parse(String(init.body))
        const row = {
          id: 'u1',
          vendorId: body.vendorId,
          vendorSlug: 'stripe',
          vendorName: 'Stripe',
          apiVersion: body.apiVersion,
        }
        usage = [row]
        return json(row, 201)
      }
      if (url === '/api/projects/p1/usage') return json(usage)
      if (url === '/api/projects/p1/usage/u1' && init?.method === 'DELETE') {
        usage = []
        return new Response(null, { status: 204 })
      }
      return new Response(null, { status: 404 })
    })
    renderApp('/projects/p1')

    expect(await screen.findByRole('heading', { name: 'Billing' })).toBeInTheDocument()
    expect(await screen.findByText('Nothing declared yet.')).toBeInTheDocument()

    await userEvent.selectOptions(screen.getByLabelText('Vendor'), 'v1')
    await userEvent.type(screen.getByLabelText('API version'), '2024-06-20')
    await userEvent.click(screen.getByRole('button', { name: 'Declare' }))

    const list = await screen.findByRole('list', { name: 'Declared usage' })
    expect(within(list).getByText('Stripe')).toBeInTheDocument()
    expect(within(list).getByText('2024-06-20')).toBeInTheDocument()
    const post = fetchMock.mock.calls.find((c) => c[1]?.method === 'POST')
    expect(JSON.parse(String(post?.[1]?.body))).toEqual({
      vendorId: 'v1',
      apiVersion: '2024-06-20',
    })

    await userEvent.click(screen.getByRole('button', { name: 'Remove Stripe 2024-06-20' }))
    expect(await screen.findByText('Nothing declared yet.')).toBeInTheDocument()
  })

  it('requires a vendor but not a version, and sends a blank version as unknown', async () => {
    let posted: unknown = null
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/vendors') return json([stripe])
      if (url === '/api/projects/p1') return json(project)
      if (url === '/api/projects/p1/usage' && init?.method === 'POST') {
        posted = JSON.parse(String(init.body))
        return json(
          {
            id: 'u1',
            vendorId: 'v1',
            vendorSlug: 'stripe',
            vendorName: 'Stripe',
            apiVersion: null,
          },
          201,
        )
      }
      return json([])
    })
    renderApp('/projects/p1')

    await userEvent.click(await screen.findByRole('button', { name: 'Declare' }))
    expect((await screen.findAllByRole('alert')).map((a) => a.textContent)).toEqual([
      'Choose a vendor',
    ])

    await userEvent.selectOptions(screen.getByLabelText('Vendor'), 'v1')
    expect(screen.getByLabelText('API version')).toHaveAttribute(
      'placeholder',
      'API version, e.g. 2024-09-30.acacia',
    )
    await userEvent.click(screen.getByRole('button', { name: 'Declare' }))
    await vi.waitFor(() => expect(posted).toEqual({ vendorId: 'v1', apiVersion: '' }))
  })

  it('explains a version the API rejects using the vendor hint', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/vendors') return json([stripe])
      if (url === '/api/projects/p1') return json(project)
      if (url === '/api/projects/p1/usage' && init?.method === 'POST') return json({}, 400)
      return json([])
    })
    renderApp('/projects/p1')

    await userEvent.selectOptions(await screen.findByLabelText('Vendor'), 'v1')
    await userEvent.type(screen.getByLabelText('API version'), 'v1')
    await userEvent.click(screen.getByRole('button', { name: 'Declare' }))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Stripe versions look like 2024-09-30.acacia',
    )
  })

  it('shows not found for a project that is not yours', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/vendors') return json([stripe])
      if (url === '/api/projects/zzz') return json({ message: 'nope' }, 404)
      return json([])
    })
    renderApp('/projects/zzz')

    expect(await screen.findByRole('alert')).toHaveTextContent('Project not found')
  })
})

describe('save failures that are not about the input', () => {
  it('says the session expired instead of blaming the version', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/me') return json(me)
      if (url === '/api/vendors') return json([stripe])
      if (url === '/api/projects/p1')
        return json({ id: 'p1', name: 'Billing', createdAt: '', declaredCount: 0 })
      if (url === '/api/projects/p1/usage' && init?.method === 'POST') return json({}, 401)
      if (url === '/api/auth/refresh') return json({}, 401)
      return json([])
    })
    renderApp('/projects/p1')

    await userEvent.selectOptions(await screen.findByLabelText('Vendor'), 'v1')
    await userEvent.click(screen.getByRole('button', { name: 'Declare' }))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Your session has expired. Sign in again.',
    )
  })
})
