import { http, type RequestHandler } from 'msw'
import type {
  AnalyticsAskResult, AnalyticsDetailRequest, AnalyticsDetailRow, AnalyticsMetric,
  AnalyticsQuery, AnalyticsReport, AnalyticsRow,
} from '../../types/analytics'
import { parseServerTime } from '../../utils/datetime'
import { compareDecimal, sumDecimal } from '../../utils/money'
import { yuan, type DbOrder, type MockDb } from '../db'
import { envelope, fail, guardStaff, ok } from './core'
import type { MockContext } from './core'

const METRIC_NAMES = {
  订单量: 'ORDER_COUNT',
  充电量: 'ENERGY_KWH',
  实收金额: 'RECEIVED',
  退款金额: 'REFUNDED',
} as const
const SCALES: Record<AnalyticsMetric, number> = { ORDER_COUNT: 0, ENERGY_KWH: 4, RECEIVED: 2, REFUNDED: 2 }
const METRIC_LIST = Object.values(METRIC_NAMES)
const DAY_MS = 86_400_000
const SHANGHAI_OFFSET_MS = 8 * 3_600_000

function serverTime(date: Date): string {
  return new Date(date.getTime() + SHANGHAI_OFFSET_MS).toISOString().slice(0, 19).replace('T', ' ')
}

function dateBefore(now: Date, days: number): string {
  return serverTime(new Date(now.getTime() - days * DAY_MS)).slice(0, 10)
}

function overviewQuery(today: Date): AnalyticsQuery {
  return {
    metrics: METRIC_LIST, from: dateBefore(today, 6), to: dateBefore(today, 0),
    groupBy: 'TOTAL', paymentScope: 'REAL',
  }
}

function metricEvent(order: DbOrder, metric: AnalyticsMetric): [Date | null, number | null] {
  switch (metric) {
    case 'ORDER_COUNT': return [order.createTime, 1]
    case 'ENERGY_KWH': return [order.endTime, order.totalEnergyKwh]
    case 'RECEIVED': {
      const cents = order.payAmount ?? order.totalAmount
      return [order.payTime, cents === null ? null : yuan(cents)]
    }
    case 'REFUNDED': return [order.refundTime, order.refundAmount === null ? null : yuan(order.refundAmount)]
  }
}

function matchingOrders(db: MockDb, query: AnalyticsQuery, metric: AnalyticsMetric) {
  // Mock 订单状态机仅处理钱包支付。
  if (query.paymentScope === 'DEMO') return []
  return db.orders.flatMap(order => {
    if (query.stationId != null && order.stationId !== query.stationId) return []
    if (query.payMethod != null && (order.payMethod ?? 1) !== query.payMethod) return []
    const [event, value] = metricEvent(order, metric)
    if (event === null || value === null) return []
    const businessTime = serverTime(event)
    const day = businessTime.slice(0, 10)
    if (day < query.from || day > query.to) return []
    return [{ order, day, businessTime, value }]
  })
}

function stationLabel(db: MockDb, stationId: number): string {
  return db.stations.find(station => station.id === stationId)?.name ?? '站点 #' + stationId
}

function buildReport(db: MockDb, query: AnalyticsQuery): AnalyticsReport {
  const buckets = new Map<number | string, { row: AnalyticsRow; values: Partial<Record<AnalyticsMetric, number[]>> }>()
  for (const metric of query.metrics) {
    for (const { order, day, value } of matchingOrders(db, query, metric)) {
      const stationId = query.groupBy === 'STATION' ? order.stationId : null
      const bucketDay = query.groupBy === 'DAY' ? day : null
      const key = stationId ?? bucketDay ?? 'TOTAL'
      let bucket = buckets.get(key)
      if (!bucket) {
        const label = stationId === null ? bucketDay ?? '合计' : stationLabel(db, stationId)
        bucket = { row: { stationId, day: bucketDay, label, values: {} }, values: {} }
        buckets.set(key, bucket)
      }
      const amounts = bucket.values[metric] ??= []
      amounts.push(value)
    }
  }
  const rows = Array.from(buckets.values(), ({ row, values }) => {
    for (const metric of query.metrics) {
      row.values[metric] = sumDecimal(values[metric] ?? [], SCALES[metric])
    }
    return row
  })
  const sortBy = query.sortBy
  rows.sort((left, right) => {
    const identity = (left.stationId ?? 0) - (right.stationId ?? 0) || (left.day ?? '').localeCompare(right.day ?? '')
    if (!sortBy) return identity
    const result = compareDecimal(left.values[sortBy], right.values[sortBy], SCALES[sortBy])
    return (query.ascending ? result : -result) || identity
  })
  return { query, rows, stationName: query.stationId == null ? null : stationLabel(db, query.stationId) }
}

export function askMockAnalytics(db: MockDb, question: string, paymentScope: AnalyticsQuery['paymentScope']): AnalyticsAskResult {
  // 只解释可完整识别的示例格式，避免把无法识别的条件丢弃后返回更大范围的结果。
  const match = /^(近(\d{1,3})天|本月|今天)(各站|按站点|每天|按天)?((?:订单量|充电量|实收金额|退款金额)(?:和(?:订单量|充电量|实收金额|退款金额))*)(?:[，,]?(从高到低|从低到高))?[？?]?$/
    .exec(question.replace(/\s/g, ''))
  if (!match) {
    return { report: null, clarification: '请补充要查询的指标和时间范围，可选择上方的问题示例。' }
  }
  const [, period, days, grouping, names, order] = match
  const now = new Date()
  const to = dateBefore(now, 0)
  const recentDays = Number(days ?? 1)
  if (recentDays < 1 || recentDays > 366) {
    return { report: null, clarification: '请选择不超过 366 天的有效日期范围。' }
  }
  const from = period === '本月' ? to.slice(0, 7) + '-01' : dateBefore(now, recentDays - 1)
  const metrics = [...new Set(names.split('和').map(name => METRIC_NAMES[name as keyof typeof METRIC_NAMES]))]
  const groupBy = grouping === '各站' || grouping === '按站点' ? 'STATION'
    : grouping === '每天' || grouping === '按天' ? 'DAY' : 'TOTAL'
  const query: AnalyticsQuery = {
    metrics, from, to, groupBy, paymentScope,
    sortBy: order ? metrics[0] : null, ascending: order ? order === '从低到高' : null,
  }
  return { report: buildReport(db, query), clarification: null }
}

function validDetailBucket({ query, stationId, day }: AnalyticsDetailRequest): boolean {
  switch (query.groupBy ?? 'TOTAL') {
    case 'TOTAL':
      return stationId == null && day == null
    case 'STATION':
      return day == null && stationId != null && Number.isInteger(stationId) && stationId > 0
        && (query.stationId == null || query.stationId === stationId)
    case 'DAY':
      return stationId == null && typeof day === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(day)
        && parseServerTime(day) !== null && day >= query.from && day <= query.to
    default:
      return false
  }
}

export function adminAnalyticsHandlers(ctx: MockContext): RequestHandler[] {
  return [
    http.get('/api/admin/analytics/overview', ({ request }) => envelope(ctx, () => {
      const guard = guardStaff(ctx, request)
      if (!guard.ok) return guard.response
      return ok(buildReport(ctx.db, overviewQuery(new Date())))
    })),
    http.post('/api/admin/analytics/ask', ({ request }) => envelope(ctx, async () => {
      const guard = guardStaff(ctx, request)
      if (!guard.ok) return guard.response
      const { question, paymentScope = 'REAL' } = await request.json() as {
        question?: string
        paymentScope?: AnalyticsQuery['paymentScope']
      }
      if (!question?.trim() || question.length > 300) return fail('请输入 1 至 300 字的经营问题')
      return ok(askMockAnalytics(ctx.db, question, paymentScope))
    })),
    http.post('/api/admin/analytics/details', ({ request }) => envelope(ctx, async () => {
      const guard = guardStaff(ctx, request)
      if (!guard.ok) return guard.response
      const details = await request.json() as AnalyticsDetailRequest
      const { query, metric, stationId, day, pageNum, pageSize } = details
      if (!query?.metrics.includes(metric) || pageNum < 1 || pageSize < 1 || pageSize > 100) {
        return fail('明细查询的条件或分页参数无效')
      }

      if (!validDetailBucket(details)) return fail('明细分组超出了汇总查询范围')

      const filters = { ...query, stationId: stationId ?? query.stationId, from: day ?? query.from, to: day ?? query.to }
      const rows = matchingOrders(ctx.db, filters, metric)
        .sort((a, b) => b.businessTime.localeCompare(a.businessTime) || b.order.id - a.order.id)
      const start = (pageNum - 1) * pageSize
      const records: AnalyticsDetailRow[] = rows.slice(start, start + pageSize).map(({ order, businessTime, value }) => ({
        id: order.id,
        orderNo: order.orderNo,
        stationName: stationLabel(ctx.db, order.stationId),
        businessTime,
        payMethod: order.payMethod ?? 1,
        paymentMode: 'wallet',
        value: sumDecimal([value], SCALES[metric]),
      }))
      return ok({ total: rows.length, records })
    })),
  ]
}
