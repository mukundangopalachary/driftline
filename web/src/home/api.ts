import { useQuery } from '@tanstack/react-query'
import type { AlertGroup } from '../alerts/api.ts'
import { request } from '../projects/api.ts'

export type FeedEntry = { projectId: string; projectName: string; group: AlertGroup }

export type ProjectLine = {
  id: string
  name: string
  declaredCount: number
  openAlerts: number
  repositories: number
  endpointsSeen: number
  apiKeys: number
}

export type Home = {
  plan: 'free' | 'premium'
  perEndpoint: boolean
  openAlerts: number
  inCode: number
  inTraffic: number
  /** Deadlines in the next 30 days, soonest first. */
  due: FeedEntry[]
  /** Newest first. */
  feed: FeedEntry[]
  projects: ProjectLine[]
}

export const useHome = () =>
  useQuery({ queryKey: ['home'], queryFn: () => request<Home>('/api/home') })
