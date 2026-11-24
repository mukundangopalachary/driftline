import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { json, request } from '../projects/api.ts'

export type ScanSummary = {
  id: string
  commitSha: string
  status: 'queued' | 'running' | 'succeeded' | 'failed'
  attempts: number
  filesScanned: number | null
  truncated: string | null
  error: string | null
  queuedAt: string
  finishedAt: string | null
  usageCount: number
}

export type ConnectedRepo = {
  id: string
  owner: string
  name: string
  defaultBranch: string | null
  appAccess: boolean
  lastScan: ScanSummary | null
}

export type AvailableRepo = {
  installationId: number
  owner: string
  name: string
  isPrivate: boolean
  connected: boolean
}

export type Usage = {
  vendorSlug: string
  vendorName: string
  httpMethod: string | null
  path: string | null
  file: string
  line: number
  column: number
  kind: 'sdk' | 'url' | 'model'
  symbol: string
  model: string | null
  /** The line before, the line and the line after, secrets masked (decisions/0031). */
  snippet: string | null
}

const reposKey = (projectId: string) => ['projects', projectId, 'repositories'] as const

export const useGithubStatus = () =>
  useQuery({
    queryKey: ['github', 'status'],
    queryFn: () => request<{ configured: boolean }>('/api/github/status'),
    staleTime: 300_000,
  })

export const useRepositories = (projectId: string) =>
  useQuery({
    queryKey: reposKey(projectId),
    queryFn: () => request<ConnectedRepo[]>(`/api/projects/${projectId}/repositories`),
    // Keep refreshing while a scan is waiting or running.
    refetchInterval: (query) =>
      query.state.data?.some(
        (r) => r.lastScan?.status === 'queued' || r.lastScan?.status === 'running',
      )
        ? 3000
        : false,
  })

export const useAvailableRepositories = (projectId: string, enabled: boolean) =>
  useQuery({
    queryKey: [...reposKey(projectId), 'available'],
    queryFn: () => request<AvailableRepo[]>(`/api/projects/${projectId}/github/repositories`),
    enabled,
  })

export type AuditEvent = {
  at: string
  action: string
  actorType: 'user' | 'system' | 'github'
  commitSha: string | null
}

export const useActivity = (projectId: string, repoId: string, enabled: boolean) =>
  useQuery({
    queryKey: [...reposKey(projectId), repoId, 'activity'],
    queryFn: () =>
      request<AuditEvent[]>(`/api/projects/${projectId}/repositories/${repoId}/activity`),
    enabled,
  })

export const useUsage = (projectId: string, repoId: string, enabled: boolean) =>
  useQuery({
    queryKey: [...reposKey(projectId), repoId, 'usage'],
    queryFn: () => request<Usage[]>(`/api/projects/${projectId}/repositories/${repoId}/usage`),
    enabled,
  })

export function useInstallGithub(projectId: string) {
  return useMutation({
    mutationFn: () =>
      request<{ url: string }>(`/api/projects/${projectId}/github/install`, { method: 'POST' }),
    onSuccess: ({ url }) => {
      window.location.assign(url)
    },
  })
}

export function useConnectRepository(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (v: { owner: string; name: string }) =>
      request<ConnectedRepo>(`/api/projects/${projectId}/repositories`, json('POST', v)),
    onSuccess: () => client.invalidateQueries({ queryKey: reposKey(projectId) }),
  })
}

export function useRemoveRepository(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (repoId: string) =>
      request<void>(`/api/projects/${projectId}/repositories/${repoId}`, { method: 'DELETE' }),
    onSuccess: () => client.invalidateQueries({ queryKey: reposKey(projectId) }),
  })
}

export function useRescan(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (repoId: string) =>
      request<{ scanId: string; created: boolean }>(
        `/api/projects/${projectId}/repositories/${repoId}/scans`,
        { method: 'POST' },
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: reposKey(projectId) }),
  })
}
