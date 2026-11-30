import { pageOrders } from './order'
import { http } from './http'

export type CountKey = 'station' | 'charger' | 'connector' | 'member'

const COUNT_URL: Record<CountKey, string> = {
  station: '/api/admin/station/page',
  charger: '/api/admin/charger/page',
  connector: '/api/admin/connector/page',
  member: '/api/admin/member/page',
}

export async function fetchTotal(key: CountKey): Promise<number> {
  const { total } = await http.page<unknown>(COUNT_URL[key], { pageNum: 1, pageSize: 1 })
  return total
}

export function fetchRecentOrders({ begin, end }: { begin: string; end: string }) {
  return pageOrders({ pageNum: 1, pageSize: 8, createTimeFrom: begin, createTimeTo: end })
}

/** 限制工作台同时请求的数量，等一组请求结束再加载下一组。 */
export async function mapLimit<T>(
  limit: number,
  items: readonly T[],
  task: (item: T) => Promise<void>,
): Promise<void> {
  let cursor = 0
  async function worker(): Promise<void> {
    while (cursor < items.length) {
      const index = cursor++
      await task(items[index])
    }
  }
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker))
}
