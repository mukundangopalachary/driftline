import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { json, request } from '../projects/api.ts'

export type ChangeType = 'breaking' | 'deprecation' | 'additive' | 'docs_only'
export type Severity = 'high' | 'medium' | 'low'
export type AlertMode = 'digest' | 'high_immediate' | 'immediate'

export type AlertItem = {
  alertId: string
  severity: Severity
  summary: string
  endpoints: string | null
  sourceUrl: string
  sourceQuote: string
  quoteTruncated: boolean
  /** Found in the project's code by a repository scan (decisions/0030), with where. */
  inCode: boolean
  locations: string[]
  /** Calls to what changed seen from the project's app in the last 30 days (decisions/0034). */
  trafficCalls: number
}

/** Alerts of one vendor, change type and date. Items are only filled for premium users. */
export type AlertGroup = {
  key: string
  vendorId: string
  vendorName: string
  changeType: ChangeType
  severity: Severity
  count: number
  effectiveDate: string | null
  detectedOn: string
  acknowledged: boolean
  snoozedUntil: string | null
  muted: boolean
  alertIds: string[]
  items: AlertItem[]
  hiddenItems: number
  /** How many changes in the group touch the project's code. */
  inCode: number
  /** How many changes in the group touch endpoints the app was seen calling, and the calls in 30 days. */
  inTraffic: number
  trafficCalls: number
}

export type AlertList = { plan: 'free' | 'premium'; perEndpoint: boolean; groups: AlertGroup[] }

export type AlertSettings = {
  alertMode: AlertMode | null
  effectiveMode: AlertMode
  allowedModes: AlertMode[]
  slackConfigured: boolean
  slackHint: string | null
  alertEmail: string | null
  mutedVendorIds: string[]
}

const alertsKey = (projectId: string) => ['projects', projectId, 'alerts'] as const
const settingsKey = (projectId: string) => ['projects', projectId, 'alert-settings'] as const

export const useAlerts = (projectId: string, includeAcknowledged: boolean) =>
  useQuery({
    queryKey: [...alertsKey(projectId), includeAcknowledged],
    queryFn: () =>
      request<AlertList>(
        `/api/projects/${projectId}/alerts?includeAcknowledged=${includeAcknowledged}`,
      ),
  })

export const useAlertSettings = (projectId: string) =>
  useQuery({
    queryKey: settingsKey(projectId),
    queryFn: () => request<AlertSettings>(`/api/projects/${projectId}/alert-settings`),
  })

export function useAcknowledge(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (alertIds: string[]) =>
      request<{ updated: number }>(
        `/api/projects/${projectId}/alerts/acknowledge`,
        json('POST', { alertIds }),
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: alertsKey(projectId) }),
  })
}

export function useSnooze(projectId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (v: { alertIds: string[]; days: number }) =>
      request<{ updated: number }>(`/api/projects/${projectId}/alerts/snooze`, json('POST', v)),
    onSuccess: () => client.invalidateQueries({ queryKey: alertsKey(projectId) }),
  })
}

function useSettingsMutation<V>(projectId: string, call: (v: V) => Promise<AlertSettings>) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: call,
    onSuccess: (settings) => {
      client.setQueryData(settingsKey(projectId), settings)
      // Mutes change what the alert list shows.
      void client.invalidateQueries({ queryKey: alertsKey(projectId) })
    },
  })
}

export const useSetAlertMode = (projectId: string) =>
  useSettingsMutation(projectId, (alertMode: AlertMode | null) =>
    request<AlertSettings>(
      `/api/projects/${projectId}/alert-settings/mode`,
      json('PUT', { alertMode }),
    ),
  )

export const useSetSlack = (projectId: string) =>
  useSettingsMutation(projectId, (webhookUrl: string | null) =>
    request<AlertSettings>(
      `/api/projects/${projectId}/alert-settings/slack`,
      json('PUT', { webhookUrl }),
    ),
  )

export const useMute = (projectId: string) =>
  useSettingsMutation(projectId, (v: { vendorId: string; muted: boolean }) =>
    request<AlertSettings>(`/api/projects/${projectId}/mutes/${v.vendorId}`, {
      method: v.muted ? 'PUT' : 'DELETE',
    }),
  )
