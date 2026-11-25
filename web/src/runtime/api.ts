import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { json, request } from '../projects/api.ts'

export type ApiKeyInfo = {
  id: string
  name: string
  keyPrefix: string
  createdAt: string
  lastUsedAt: string | null
  revokedAt: string | null
}

/** The only response that carries the full key. It is not stored and cannot be shown again. */
export type CreatedKey = { id: string; name: string; key: string; keyPrefix: string }

const keysKey = (projectId: string) => ['projects', projectId, 'api-keys'] as const

export const useApiKeys = (projectId: string) =>
  useQuery({
    queryKey: keysKey(projectId),
    queryFn: () => request<ApiKeyInfo[]>(`/api/projects/${projectId}/api-keys`),
  })

export function useCreateApiKey(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (name: string) =>
      request<CreatedKey>(`/api/projects/${projectId}/api-keys`, json('POST', { name })),
    onSuccess: () => client.invalidateQueries({ queryKey: keysKey(projectId) }),
  })
}

export function useRevokeApiKey(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (keyId: string) =>
      request<void>(`/api/projects/${projectId}/api-keys/${keyId}`, { method: 'DELETE' }),
    onSuccess: () => client.invalidateQueries({ queryKey: keysKey(projectId) }),
  })
}

export type RuntimeEndpoint = {
  vendorSlug: string
  vendorName: string
  method: string
  path: string
  apiVersion: string | null
  calls: number
  errors: number
  lastSeen: string
  deprecation: string | null
  sunset: string | null
}

export const useRuntimeUsage = (projectId: string) =>
  useQuery({
    queryKey: ['projects', projectId, 'runtime-usage'],
    queryFn: () => request<RuntimeEndpoint[]>(`/api/projects/${projectId}/runtime-usage`),
  })
