import { http, type RequestHandler } from 'msw'
import { CHARGER_STATUS, CONNECTOR_STATUS, TICKET_SOURCE, TICKET_STATUS } from '../../constants/dicts'
import type { MaintenanceTicketVO } from '../../types/admin'
import type { AssistantDevice, AssistantQuestion, AssistantReply, AssistantTicketDraft } from '../../types/assistant'
import { ts, tsRequired, type DbCharger } from '../db'
import { askMockAnalytics } from './admin-analytics'
import { envelope, fail, guardStaff, ok, type MockContext } from './core'

const BASE = '/api/admin/assistant'

export function adminAssistantHandlers(ctx: MockContext, tickets: Map<number, MaintenanceTicketVO>): RequestHandler[] {
  const drafts = new Map<string, { draft: AssistantTicketDraft; staffId: number; ticketNo?: string }>()

  function deviceRow(charger: DbCharger, includeDetails: boolean): AssistantDevice {
    const now = ctx.db.now()
    return {
      id: charger.id, stationId: charger.stationId, deviceNo: charger.deviceNo, name: charger.name,
      stationName: ctx.db.stations.find(station => station.id === charger.stationId)?.name ?? null,
      status: CHARGER_STATUS.label(charger.status), lastHeartbeat: ts(charger.lastHeartbeatTime),
      guns: includeDetails ? ctx.db.connectors.filter(gun => gun.chargerId === charger.id)
        .map(gun => ({ no: gun.gunNo, status: CONNECTOR_STATUS.label(gun.status) })) : [],
      alarms: includeDetails ? [{ id: 1, code: 'E-021', level: 2, recovered: false, at: tsRequired(now) }] : [],
    }
  }

  return [
    http.get(`${BASE}/status`, ({ request }) => envelope(ctx, () => {
      const auth = guardStaff(ctx, request)
      return auth.ok ? ok({ configured: true, provider: '示例数据', demo: true }) : auth.response
    })),
    http.post(`${BASE}/chat`, ({ request }) => envelope(ctx, async () => {
      const auth = guardStaff(ctx, request)
      if (!auth.ok) return auth.response
      const { question, history, paymentScope } = await request.json() as AssistantQuestion
      if (!question?.trim() || question.length > 500) return fail('请输入 1 至 500 字的问题')

      const text = question.trim()
      const reply: AssistantReply = { answer: '', reports: [], devices: [], tickets: [], references: [], ticketDraft: null }
      const answers: string[] = []
      const parts = text.split(/\s*(?:[；;]|[，,]?\s*(?:另外|同时再))\s*/)
      for (const part of parts) {
        const data = askMockAnalytics(ctx.db, part, paymentScope)
        if (data.report) reply.reports.push(data.report)
      }
      if (reply.reports.length) answers.push('已按所选支付口径查询，点击报表数值可以核对订单。')
      const askForDraft = /起草|拟.{0,6}工单|生成.{0,6}工单|建单/.test(text)
      if (text.includes('离线') && !askForDraft) {
        const offline = ctx.db.chargers.filter(charger => charger.status === 0)
        reply.devices.push({ title: '离线设备', total: offline.length, rows: offline.slice(0, 8).map(charger => deviceRow(charger, false)) })
        answers.push(offline.length ? `演示库共有 ${offline.length} 台离线充电桩。` : '演示库当前没有离线充电桩。')
      }
      if (askForDraft || text.includes('告警')) {
        const deviceId = (value: string) => value.match(/(?:桩\s*#?\s*(\d+)|(\d+)\s*号桩)/)?.slice(1).find(Boolean)
        const prior = history?.slice().reverse() ?? []
        const id = deviceId(text) ?? prior.find(item => item.deviceIds?.length)?.deviceIds?.[0]
          ?? prior.map(item => deviceId(item.question)).find(Boolean)
        const charger = ctx.db.chargers.find(item => item.id === Number(id))
        if (!charger) {
          answers.push('请提供设备编号或桩 ID。演示示例可以查询 1 号桩。')
        } else {
          const device = deviceRow(charger, true)
          reply.devices.push({ title: '设备详情', total: 1, rows: [device] })
          reply.references.push({ title: 'E-021 告警核对', source: '示例运维说明', excerpt: '核对告警时间、设备状态和心跳记录，确认影响范围后安排巡检。' })
          answers.push('已找到这台设备及其演示告警。可以核对下方的状态和心跳。')
          if (askForDraft) {
            const draft: AssistantTicketDraft = {
              draftId: crypto.randomUUID(), chargerId: charger.id, chargerName: charger.name, alarmId: 1,
              title: '设备告警巡检', content: '核对设备心跳、告警记录和现场状态，记录检查结果。',
              expiresAt: tsRequired(new Date(ctx.db.now().getTime() + 30 * 60_000)),
            }
            drafts.set(draft.draftId, { draft, staffId: auth.ctx.staffId })
            reply.ticketDraft = draft
            answers.push('已准备好巡检工单草稿。')
          }
        }
      }
      if (parts.some(part => part.includes('工单') && !/起草|拟|生成|建单/.test(part))) {
        const status = ['待处理', '处理中', '已完成'].findIndex(label => text.includes(label))
        const rows = [...tickets.values()].filter(ticket => status < 0 || ticket.status === status)
        reply.tickets.push({ title: status < 0 ? '工单记录' : `${TICKET_STATUS.label(status)}工单`, total: rows.length,
          rows: rows.slice(-8).reverse().map(ticket => ({
            ticketNo: ticket.ticketNo, title: ticket.title, status: ticket.statusLabel,
            chargerName: ticket.chargerName, alarmId: ticket.alarmId, createdAt: ticket.createTime,
          })),
        })
        answers.push(`已查询演示工单，匹配 ${rows.length} 条。`)
      }
      reply.answer = answers.join('\n') || '可以使用示例查看演示报表、离线设备和工单。'
      return ok(reply)
    })),
    http.post(`${BASE}/ticket-drafts/:id/confirm`, ({ request, params }) => envelope(ctx, () => {
      const auth = guardStaff(ctx, request)
      if (!auth.ok) return auth.response
      const saved = drafts.get(String(params.id))
      if (!saved || saved.staffId !== auth.ctx.staffId) return fail('工单草稿不存在或已失效，请重新生成')
      if (saved.ticketNo) return ok(saved.ticketNo)
      if (saved.draft.expiresAt <= tsRequired(ctx.db.now())) return fail('工单草稿不存在或已失效，请重新生成')
      const charger = ctx.db.chargers.find(item => item.id === saved.draft.chargerId)
      if (!charger) return fail('关联设备已不存在，请重新核对')
      const id = Math.max(0, ...tickets.keys()) + 1
      const date = tsRequired(ctx.db.now())
      const ticketNo = `MT${date.slice(0, 10).replaceAll('-', '')}${String(id).padStart(4, '0')}`
      const { draft } = saved
      tickets.set(id, {
        id, ticketNo, chargerId: draft.chargerId, chargerName: draft.chargerName,
        stationId: charger.stationId,
        alarmId: draft.alarmId, source: 2, sourceLabel: TICKET_SOURCE.label(2), status: 0, statusLabel: TICKET_STATUS.label(0),
        title: draft.title, content: draft.content, createTime: date, updateTime: date,
      })
      saved.ticketNo = ticketNo
      return ok(ticketNo)
    })),
  ]
}
