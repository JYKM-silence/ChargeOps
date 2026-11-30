/** 历史运维工单的列表与状态接口。 */
import { http } from './http'
import type {
  MaintenanceTicketPageQuery,
  MaintenanceTicketStatusDTO,
  MaintenanceTicketVO,
  Paged,
} from '@chargeops/shared'

const BASE = '/api/admin/maintenance-ticket'

export function pageTickets(query: MaintenanceTicketPageQuery): Promise<Paged<MaintenanceTicketVO>> {
  return http.page<MaintenanceTicketVO>(`${BASE}/page`, query)
}

/** 重复提交相同状态时，后端会直接返回。 */
export function updateTicketStatus(
  id: number | string,
  dto: MaintenanceTicketStatusDTO,
): Promise<null> {
  return http.put<null>(`${BASE}/${id}/status`, dto)
}
