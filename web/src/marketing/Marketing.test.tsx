import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../App.tsx'

const fetchMock = vi.fn<typeof fetch>()
afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
})

function renderAt(route: string) {
  fetchMock.mockImplementation(async () => new Response(null, { status: 401 }))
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

describe('public pages', () => {
  it('shows the landing page to a signed-out visitor, with the example alert marked as an example', async () => {
    renderAt('/')
    expect(
      await screen.findByRole('heading', { level: 1, name: /which API changes break your code/ }),
    ).toBeInTheDocument()
    expect(screen.getByLabelText('Example alert')).toHaveTextContent('An example. Names, numbers and dates are made up.')
    expect(screen.getAllByRole('link', { name: 'Sign in with GitHub' })[0]).toHaveAttribute('href', '/login')
  })

  it('navigates to how it works and about from the header', async () => {
    renderAt('/')
    await userEvent.click((await screen.findAllByRole('link', { name: 'How it works' }))[0]!)
    expect(await screen.findByRole('heading', { level: 1, name: 'How Driftline works' })).toBeInTheDocument()
    await userEvent.click(screen.getAllByRole('link', { name: 'About' })[0]!)
    expect(await screen.findByRole('heading', { level: 1, name: 'About Driftline' })).toBeInTheDocument()
  })
})
