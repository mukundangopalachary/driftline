import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'

const fetchMock = vi.fn<typeof fetch>()
const me = { id: 'u1', githubLogin: 'octocat', name: null, avatarUrl: null, email: null, plan: 'free' }
const json = (body: unknown) =>
  new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } })

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

describe('account page', () => {
  it('deletes the account only after the login is typed, then signs the user out', async () => {
    let deleted: unknown = null
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url === '/api/auth/account' && init?.method === 'DELETE') {
        deleted = JSON.parse(String(init.body))
        return new Response(null, { status: 204 })
      }
      if (url === '/api/auth/me') return deleted ? new Response(null, { status: 401 }) : json(me)
      return json([])
    })
    vi.stubGlobal('fetch', fetchMock)
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    render(
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={['/account']}>
          <App />
        </MemoryRouter>
      </QueryClientProvider>,
    )

    const button = await screen.findByRole('button', { name: 'Delete my account' })
    expect(button).toBeDisabled()
    await userEvent.type(screen.getByLabelText(/Type your GitHub login/), 'wrong')
    expect(button).toBeDisabled()
    await userEvent.clear(screen.getByLabelText(/Type your GitHub login/))
    await userEvent.type(screen.getByLabelText(/Type your GitHub login/), 'OctoCat')
    expect(button).toBeEnabled()
    await userEvent.click(button)

    await vi.waitFor(() => expect(deleted).toEqual({ confirm: 'OctoCat' }))
    expect(await screen.findByRole('heading', { level: 1, name: /which API changes break your code/ })).toBeInTheDocument()
  })
})
