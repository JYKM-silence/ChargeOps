import type { AnalyticsPaymentScope, AnalyticsReport } from './analytics'

export interface AssistantStatus {
  configured: boolean
  provider: string
  demo: boolean
}

export interface AssistantHistory {
  question: string
  answer: string
  deviceIds?: number[]
}

export interface AssistantQuestion {
  question: string
  paymentScope: AnalyticsPaymentScope
  history: AssistantHistory[]
}

export interface AssistantReply {
  answer: string
  reports: AnalyticsReport[]
  devices: AssistantMatches<AssistantDevice>[]
  tickets: AssistantMatches<AssistantTicket>[]
  references: AssistantReference[]
  ticketDraft: AssistantTicketDraft | null
}

export interface AssistantMatches<T> {
  title: string
  total: number
  rows: T[]
}

export interface AssistantDevice {
  id: number
  stationId: number
  stationName: string | null
  deviceNo: string
  name: string
  status: string | null
  lastHeartbeat: string | null
  guns: { no: string; status: string }[]
  alarms: { id: number; code: string; level: number; recovered: boolean; at: string | null }[]
}

export interface AssistantTicket {
  ticketNo: string
  title: string
  status: string | null
  chargerName: string | null
  alarmId: number | null
  createdAt: string | null
}

export interface AssistantReference {
  title: string
  source: string
  excerpt: string
}

export interface AssistantTicketDraft {
  draftId: string
  chargerId: number
  chargerName: string
  alarmId: number | null
  title: string
  content: string
  expiresAt: string
}
