import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import ApiKeysPanel from './ApiKeysPanel.tsx'

const fetchMock = vi.fn<typeof fetch>()
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

function setup(listed: unknown[]) {
  let posted = false
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    if (url === '/api/projects/p1/api-keys' && init?.method === 'POST') {
      posted = true
      return json({ id: 'k2', name: 'prod', key: 'dlk_secretvalue', keyPrefix: 'dlk_secr' }, 201)
    }
    if (url === '/api/projects/p1/api-keys') return json(listed)
    return json([])
  })
  vi.stubGlobal('fetch', fetchMock)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <ApiKeysPanel projectId="p1" />
      </MemoryRouter>
    </QueryClientProvider>,
  )
  return () => posted
}

describe('API keys panel', () => {
  it('lists keys by prefix only and never shows a full key', async () => {
    setup([
      { id: 'k1', name: 'default', keyPrefix: 'dlk_abcd', createdAt: '2026-11-25T10:00:00Z', lastUsedAt: null, revokedAt: null },
    ])
    expect(await screen.findByText('default')).toBeInTheDocument()
    expect(screen.getByText('dlk_abcd…')).toBeInTheDocument()
    expect(screen.getByText(/never used/)).toBeInTheDocument()
  })

  it('shows a new key once, with a warning, and can dismiss it', async () => {
    const posted = setup([])
    const user = userEvent.setup()
    await user.type(await screen.findByLabelText('Key name'), 'prod')
    await user.click(screen.getByRole('button', { name: 'Create key' }))
    expect(await screen.findByLabelText('New API key')).toHaveTextContent('dlk_secretvalue')
    expect(screen.getByText(/will not be shown again/)).toBeInTheDocument()
    expect(posted()).toBe(true)
    await user.click(screen.getByRole('button', { name: 'I have saved it' }))
    expect(screen.queryByText('dlk_secretvalue')).not.toBeInTheDocument()
  })
})
