import { h5Session, type OrderCreateDTO } from '@chargeops/shared'

export interface ChargingIntent {
  key: string
  dto: OrderCreateDTO
}

// 一页刷新或重进站点时，可能仍有已经提交、尚未收到订单号的启动请求。
function storageKey(stationId: number): string {
  return `chargeops:h5:charging-start:${h5Session.get()?.subject}:${stationId}`
}

export function readChargingIntent(stationId: number): ChargingIntent | null {
  try {
    const raw = sessionStorage.getItem(storageKey(stationId))
    if (!raw) return null
    const intent = JSON.parse(raw) as ChargingIntent
    const dto = intent?.dto
    if (typeof intent?.key !== 'string' || dto?.stationId !== stationId ||
      !Number.isSafeInteger(dto.connectorId) || !Number.isSafeInteger(dto.chargerId) ||
      ![1, 2, 3].includes(dto.payMethod)) return null
    return intent
  } catch {
    return null
  }
}

export function persistChargingIntent(stationId: number, intent: ChargingIntent | null): void {
  try {
    const key = storageKey(stationId)
    if (intent) sessionStorage.setItem(key, JSON.stringify(intent))
    else sessionStorage.removeItem(key)
  } catch {
    // 存储受限时，当前页面仍持有原请求，可原键重试。
  }
}

export function newChargingIntent(dto: OrderCreateDTO): ChargingIntent {
  if (typeof crypto.randomUUID === 'function') return { key: crypto.randomUUID(), dto }
  // 局域网 HTTP 演示在部分手机上只有 getRandomValues。按 UUID v4 设置版本和变体位。
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6]! & 0x0f) | 0x40
  bytes[8] = (bytes[8]! & 0x3f) | 0x80
  const hex = Array.from(bytes, (value) => value.toString(16).padStart(2, '0')).join('')
  return { key: `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`, dto }
}
