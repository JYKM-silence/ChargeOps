import {
  formatMoney,
  type AnalyticsDetailRequest,
  type AnalyticsGrouping,
  type AnalyticsMetric,
  type AnalyticsPaymentScope,
} from '@chargeops/shared'

export const PAYMENT_SCOPE_LABELS: Record<AnalyticsPaymentScope, string> = {
  REAL: '实际支付口径',
  DEMO: '演示支付口径',
  ALL: '全部支付口径（含演示）',
}

export const GROUPING_LABELS: Record<AnalyticsGrouping, string> = {
  TOTAL: '汇总',
  STATION: '按站点',
  DAY: '按天',
}

export const METRICS = {
  ORDER_COUNT: { label: '订单量', unit: '单', scale: 0, event: '建单时间' },
  ENERGY_KWH: { label: '充电量', unit: 'kWh', scale: 4, event: '充电结束时间' },
  RECEIVED: { label: '实收金额', unit: '元', scale: 2, event: '支付成功时间' },
  REFUNDED: { label: '退款金额', unit: '元', scale: 2, event: '退款成功时间' },
} satisfies Record<AnalyticsMetric, { label: string; unit: string; scale: number; event: string }>

export function formatMetric(metric: AnalyticsMetric, value: string): string {
  return formatMoney(value, METRICS[metric].scale)
}

export type AnalyticsDetailTarget = Omit<AnalyticsDetailRequest, 'pageNum' | 'pageSize'> & {
  label: string
}
