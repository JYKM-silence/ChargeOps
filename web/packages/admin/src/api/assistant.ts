import type { AssistantQuestion, AssistantReply, AssistantStatus } from '@chargeops/shared'
import { http } from './http'

const BASE = '/api/admin/assistant'

export async function fetchAssistantStatus(): Promise<AssistantStatus> {
  const status = await http.get<AssistantStatus>(`${BASE}/status`, undefined, { silent: true })
  if (!status) throw new Error('暂时无法读取助手状态')
  return status
}

export async function askAssistant(request: AssistantQuestion, signal: AbortSignal): Promise<AssistantReply> {
  const reply = await http.post<AssistantReply>(`${BASE}/chat`, request, { timeout: 40_000, signal, silent: true })
  if (!reply) throw new Error('未收到回复，请稍后重试')
  return reply
}

export async function confirmTicketDraft(draftId: string): Promise<string> {
  const ticketNo = await http.post<string>(`${BASE}/ticket-drafts/${draftId}/confirm`, undefined, { silent: true })
  if (!ticketNo) throw new Error('未收到工单号，请点击重试')
  return ticketNo
}
