import type {
  AnalyticsDetailRequest, AnalyticsDetailRow, AnalyticsReport, PageResult,
} from '@chargeops/shared'
import { http } from './http'

const BASE = '/api/admin/analytics'

function requireData<T>(data: T | null): T {
  if (data === null) throw new Error('未收到统计数据，请稍后重试')
  return data
}

export async function fetchAnalyticsOverview(): Promise<AnalyticsReport> {
  return requireData(await http.get<AnalyticsReport>(BASE + '/overview', undefined, { silent: true }))
}

export async function fetchAnalyticsDetails(
  request: AnalyticsDetailRequest,
  signal: AbortSignal,
): Promise<PageResult<AnalyticsDetailRow>> {
  return requireData(await http.post<PageResult<AnalyticsDetailRow>>(BASE + '/details', request, {
    silent: true, signal,
  }))
}
