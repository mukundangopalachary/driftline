import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { apiFetch } from '../lib/api.ts'

export type Vendor = { id: string; slug: string; name: string; versionHint: string | null }
export type Project = {
  id: string
  name: string
  createdAt: string
  declaredCount: number
  /** Only in the response to creating a project: its first API key, shown once. */
  apiKey?: string
}
export type Usage = {
  id: string
  vendorId: string
  vendorSlug: string
  vendorName: string
  apiVersion: string | null
}

/** Error with the HTTP status, so screens can tell "already exists" (409) from other failures. */
export class ApiError extends Error {
  status: number
  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

/**
 * A message for failures that have nothing to do with what the user typed, so a form never blames its input for
 * an expired session or a failed security check. Returns null for other errors.
 */
export function sessionProblem(error: unknown): string | null {
  if (!(error instanceof ApiError)) return null
  if (error.status === 401) return 'Your session has expired. Sign in again.'
  if (error.status === 403) return 'The security check failed. Reload the page and try again.'
  return null
}

export async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await apiFetch(path, init)
  if (!response.ok) {
    let message = `Request failed (${response.status})`
    try {
      const body = (await response.json()) as { message?: string }
      if (body.message) message = body.message
    } catch {
      // Not JSON. Keep the generic message.
    }
    throw new ApiError(response.status, message)
  }
  return response.status === 204 ? (undefined as T) : ((await response.json()) as T)
}

export const json = (method: string, body: unknown): RequestInit => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
})

export const useVendors = () =>
  useQuery({
    queryKey: ['vendors'],
    queryFn: () => request<Vendor[]>('/api/vendors'),
    staleTime: 300_000,
  })

export const useProjects = () =>
  useQuery({ queryKey: ['projects'], queryFn: () => request<Project[]>('/api/projects') })

export const useProject = (id: string) =>
  useQuery({
    queryKey: ['projects', id],
    queryFn: () => request<Project>(`/api/projects/${id}`),
    retry: false,
  })

export const useUsage = (projectId: string) =>
  useQuery({
    queryKey: ['projects', projectId, 'usage'],
    queryFn: () => request<Usage[]>(`/api/projects/${projectId}/usage`),
  })

export function useCreateProject() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (name: string) => request<Project>('/api/projects', json('POST', { name })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['projects'] }),
  })
}

export function useDeleteProject() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (id: string) => request<void>(`/api/projects/${id}`, { method: 'DELETE' }),
    onSuccess: () => client.invalidateQueries({ queryKey: ['projects'] }),
  })
}

export function useDeclareUsage(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (v: { vendorId: string; apiVersion: string }) =>
      request<Usage>(`/api/projects/${projectId}/usage`, json('POST', v)),
    onSuccess: () => client.invalidateQueries({ queryKey: ['projects'] }),
  })
}

export function useRemoveUsage(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (usageId: string) =>
      request<void>(`/api/projects/${projectId}/usage/${usageId}`, { method: 'DELETE' }),
    onSuccess: () => client.invalidateQueries({ queryKey: ['projects'] }),
  })
}
