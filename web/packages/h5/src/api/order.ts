import { http } from './http'
import type {
  ChargingOptionsVO,
  ChargingOrderDetailVO,
  ChargingOrderVO,
  OrderCheckoutVO,
  OrderCreateDTO,
  OrderPageQuery,
  Paged,
} from '@chargeops/shared'

const BASE = '/api/member/orders'

export function getChargingOptions(): Promise<ChargingOptionsVO | null> {
  return http.get<ChargingOptionsVO>('/api/member/charging-options')
}

/** 由站点设备或运维启动的订单。 */
export function createOrder(dto: OrderCreateDTO): Promise<ChargingOrderVO | null> {
  return http.post<ChargingOrderVO>(BASE, dto)
}

export function startCharging(dto: OrderCreateDTO, key: string): Promise<ChargingOrderVO | null> {
  return http.post<ChargingOrderVO>(`${BASE}/start-charging`, dto, {
    headers: { 'Idempotency-Key': key },
  })
}

export function stopCharging(id: number): Promise<null> {
  return http.post<null>(`${BASE}/${id}/stop-charging`)
}

export function pageOrders(query: OrderPageQuery): Promise<Paged<ChargingOrderVO>> {
  return http.page<ChargingOrderVO>(BASE, query)
}

export function getOrder(id: number | string): Promise<ChargingOrderDetailVO | null> {
  // 动作后的读取必须晚于写入，不能复用写入前已经在途的详情查询。
  return http.get<ChargingOrderDetailVO>(`${BASE}/${id}`, undefined, { noDedupe: true })
}

export function cancelOrder(id: number): Promise<null> {
  return http.post<null>(`${BASE}/${id}/cancel`)
}

export function payOrder(id: number): Promise<null> {
  return http.post<null>(`${BASE}/${id}/pay`)
}

export function checkoutOrder(id: number): Promise<OrderCheckoutVO | null> {
  return http.post<OrderCheckoutVO>(`${BASE}/${id}/checkout`)
}

export function confirmDemoPayment(id: number): Promise<null> {
  return http.post<null>(`${BASE}/${id}/confirm-demo-payment`)
}
