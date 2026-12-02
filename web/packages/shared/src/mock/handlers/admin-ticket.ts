import { http } from 'msw'
import type { RequestHandler } from 'msw'
import { TICKET_SOURCE, TICKET_STATUS } from '../../constants/dicts'
import type { MaintenanceTicketVO } from '../../types/admin'
import { tsRequired } from '../db'
import { checkPageParams, envelope, fail, guardStaff, numParam, ok, pageParams, paginate } from './core'
import type { MockContext } from './core'
import { adminAssistantHandlers } from './admin-assistant'

const BASE = '/api/admin/maintenance-ticket'

export function adminTicketHandlers(ctx: MockContext): RequestHandler[] {
  const tickets = new Map<number, MaintenanceTicketVO>()
  const charger = ctx.db.chargers[0]
  if (charger) {
    const createdAt = tsRequired(new Date(ctx.db.now().getTime() - 86400000))
    tickets.set(1, {
      id: 1,
      ticketNo: `MT${createdAt.slice(0, 10).replaceAll('-', '')}0001`,
      chargerId: charger.id,
      chargerName: charger.name,
      stationId: charger.stationId,
      alarmId: null,
      title: '充电桩离线巡检',
      content: '历史演示工单。核对最后一次设备心跳，检查现场网络连接。',
      source: 2,
      sourceLabel: TICKET_SOURCE.label(2),
      status: 0,
      statusLabel: TICKET_STATUS.label(0),
      createTime: createdAt,
      updateTime: createdAt,
    })
  }

  return [
    http.get(`${BASE}/page`, ({ request }) =>
      envelope(ctx, () => {
        const auth = guardStaff(ctx, request)
        if (!auth.ok) return auth.response
        const query = new URL(request.url).searchParams
        const invalid = checkPageParams(query)
        if (invalid) return invalid
        const { pageNum, pageSize } = pageParams(query)
        const filters = ['stationId', 'chargerId', 'status', 'source'] as const
        const ticketNo = query.get('ticketNo')?.trim()
        const rows = [...tickets.values()].filter(row => (!ticketNo || row.ticketNo === ticketNo) && filters.every(key => {
          const value = numParam(query, key)
          return value === undefined || row[key] === value
        })).sort((left, right) => right.id - left.id)
        return ok(paginate(rows, pageNum, pageSize))
      }),
    ),
    http.put(`${BASE}/:id/status`, ({ request, params }) =>
      envelope(ctx, async () => {
        const auth = guardStaff(ctx, request)
        if (!auth.ok) return auth.response
        const { status } = (await request.json()) as { status: number }
        if (!Number.isInteger(status) || status < 0 || status > 2) return fail('工单状态不合法')
        const ticket = tickets.get(Number(params.id))
        if (!ticket) return fail('工单不存在')
        if (ticket.status !== status) {
          ticket.status = status
          ticket.statusLabel = TICKET_STATUS.label(status)
          ticket.updateTime = tsRequired(ctx.db.now())
        }
        return ok()
      }),
    ),
    ...adminAssistantHandlers(ctx, tickets),
  ]
}
