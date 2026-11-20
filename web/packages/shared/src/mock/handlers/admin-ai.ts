import { http } from 'msw'
import type { RequestHandler } from 'msw'
import { TICKET_SOURCE, TICKET_STATUS } from '../../constants/dicts'
import type { AiChatDTO, AiChatVO, AiTicketDraftVO, KnowledgeChunkVO, MaintenanceTicketVO } from '../../types/admin'
import { tsRequired } from '../db'
import { checkPageParams, envelope, fail, guardStaff, numParam, ok, pageParams, paginate } from './core'
import type { MockContext } from './core'

const AI_PATH = '/api/admin/ai-ops'
const TICKET_PATH = '/api/admin/maintenance-ticket'
const DRAFT_TTL_MS = 30 * 60 * 1000
const UNAVAILABLE = '工单草稿不存在或已失效，请重新生成'

const DEMO_REFERENCE: KnowledgeChunkVO = {
  source: '演示资料',
  section: '通信中断排查',
  score: null,
  snippet: '对照告警时间检查最近的设备心跳，并核对网络连接。',
}

function referencesFor(query: string): KnowledgeChunkVO[] {
  return /通信|E-021/i.test(query) ? [DEMO_REFERENCE] : []
}

interface MockTicketDraft {
  staffId: number
  preview: AiTicketDraftVO
  stationId: number
  expiresAt: number
  ticketNo: string | null
}

export function adminAiHandlers(ctx: MockContext): RequestHandler[] {
  const drafts = new Map<string, MockTicketDraft>()
  const tickets = new Map<number, MaintenanceTicketVO>()

  return [
    http.post(`${AI_PATH}/chat`, ({ request }) =>
      envelope(ctx, async () => {
        const auth = guardStaff(ctx, request)
        if (!auth.ok) return auth.response
        const body = (await request.json()) as Partial<AiChatDTO>
        const question = body.question?.trim()
        if (!question || question.length > 500) return fail('请输入 1 到 500 个字符的问题')

        const references = referencesFor(question)
        const response: AiChatVO = {
          sessionId: body.sessionId?.trim() || crypto.randomUUID(),
          retrievalQuery: question,
          references,
          ticketDraft: null,
          answer: references.length
            ? '演示建议：核对设备最后心跳和网络连接。'
            : '演示知识库没有匹配资料，请提供充电桩 ID 或故障码。',
        }

        const wantsDraft = /建单|工单.*草稿|(?:拟|创建|生成|起草).{0,25}工单/.test(question)
        if (wantsDraft) {
          const idMatch = /(?:充电)?桩\s*(?:ID\s*)?(\d+)|(\d+)\s*号桩/i.exec(question)
          const charger = idMatch && ctx.db.chargerById(Number(idMatch[1] ?? idMatch[2]))
          if (!charger) {
            response.answer = '请提供一个现有的充电桩 ID。'
            return ok(response)
          }
          const expiresAt = Date.now() + DRAFT_TTL_MS
          const preview: AiTicketDraftVO = {
            draftId: crypto.randomUUID(),
            chargerId: charger.id,
            chargerName: charger.name,
            alarmId: null,
            title: `${charger.name}现场检查`,
            content: '演示草稿：检查设备心跳与网络连接，记录排查结论。',
            expiresAt: tsRequired(new Date(expiresAt)),
          }
          drafts.set(preview.draftId, {
            preview, stationId: charger.stationId, expiresAt, staffId: auth.ctx.staffId, ticketNo: null,
          })
          response.ticketDraft = preview
          response.answer = '已生成演示草稿，请核对设备、标题和工单内容后确认。'
        }
        return ok(response)
      }),
    ),
    http.post(`${AI_PATH}/ticket-drafts/:draftId/confirm`, ({ request, params }) =>
      envelope(ctx, () => {
        const auth = guardStaff(ctx, request)
        if (!auth.ok) return auth.response
        const draft = drafts.get(String(params.draftId))
        if (!draft || draft.staffId !== auth.ctx.staffId) return fail(UNAVAILABLE)
        if (draft.ticketNo) return ok(draft.ticketNo)
        const { chargerId, alarmId, title, content } = draft.preview
        const charger = ctx.db.chargerById(chargerId)
        if (Date.now() >= draft.expiresAt || charger?.stationId !== draft.stationId) {
          return fail(UNAVAILABLE)
        }

        const id = tickets.size + 1
        const now = tsRequired(new Date())
        const ticketNo = `MT${now.slice(0, 10).replaceAll('-', '')}${String(id).padStart(4, '0')}`
        tickets.set(id, {
          id, ticketNo, chargerId, chargerName: charger.name, stationId: draft.stationId,
          alarmId, title, content, source: 2, sourceLabel: TICKET_SOURCE.label(2),
          status: 0, statusLabel: TICKET_STATUS.label(0), createTime: now, updateTime: now,
        })
        draft.ticketNo = ticketNo
        return ok(ticketNo)
      }),
    ),
    http.get(`${TICKET_PATH}/page`, ({ request }) =>
      envelope(ctx, () => {
        const auth = guardStaff(ctx, request)
        if (!auth.ok) return auth.response
        const query = new URL(request.url).searchParams
        const invalid = checkPageParams(query)
        if (invalid) return invalid
        const { pageNum, pageSize } = pageParams(query)
        const filters = ['stationId', 'chargerId', 'status', 'source'] as const
        const rows = [...tickets.values()].reverse().filter(row => filters.every(key => {
          const value = numParam(query, key)
          return value === undefined || row[key] === value
        }))
        return ok(paginate(rows, pageNum, pageSize))
      }),
    ),
    http.put(`${TICKET_PATH}/:id/status`, ({ request, params }) =>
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
          ticket.updateTime = tsRequired(new Date())
        }
        return ok()
      }),
    ),
    http.get(`${AI_PATH}/knowledge/search`, ({ request }) =>
      envelope(ctx, () => {
        const auth = guardStaff(ctx, request)
        return auth.ok
          ? ok(referencesFor(new URL(request.url).searchParams.get('query') ?? ''))
          : auth.response
      }),
    ),
    http.post(`${AI_PATH}/knowledge/reload`, ({ request }) =>
      envelope(ctx, () => {
        const auth = guardStaff(ctx, request)
        return auth.ok ? ok(1) : auth.response
      }),
    ),
  ]
}
