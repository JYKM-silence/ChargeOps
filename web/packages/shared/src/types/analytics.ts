export type AnalyticsMetric = 'ORDER_COUNT' | 'ENERGY_KWH' | 'RECEIVED' | 'REFUNDED'
export type AnalyticsGrouping = 'TOTAL' | 'STATION' | 'DAY'
export type AnalyticsPaymentScope = 'REAL' | 'DEMO' | 'ALL'

export interface AnalyticsQuery {
  metrics: AnalyticsMetric[]
  from: string
  to: string
  groupBy: AnalyticsGrouping
  stationId?: number | null
  payMethod?: number | null
  paymentScope: AnalyticsPaymentScope
  sortBy?: AnalyticsMetric | null
  ascending?: boolean | null
}

export interface AnalyticsRow {
  stationId: number | null
  day: string | null
  label: string
  values: Partial<Record<AnalyticsMetric, string>>
}

export interface AnalyticsReport {
  query: AnalyticsQuery
  rows: AnalyticsRow[]
  stationName?: string | null
}

export interface AnalyticsAskResult {
  report: AnalyticsReport | null
  clarification: string | null
}

export interface AnalyticsDetailRequest {
  query: AnalyticsQuery
  metric: AnalyticsMetric
  stationId?: number
  day?: string
  pageNum: number
  pageSize: number
}

export interface AnalyticsDetailRow {
  id: number
  orderNo: string
  stationName: string
  businessTime: string
  value: string
  payMethod: number | null
  paymentMode: string | null
}
