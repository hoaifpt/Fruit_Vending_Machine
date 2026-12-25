// ĐX-4 default "Ngăn sắp hết" threshold (GET/PUT /inventory-settings, ADMIN): the number of sellable boxes at or under
// which a slot without its own threshold raises LOW_STOCK. A slot's own threshold (machine detail, slot form) wins.
import { ApiError } from '../api/client.ts'
import type { InventorySettings, UpdateInventorySettingsBody } from '../api/resources.ts'

/** The backend's range (UpdateInventorySettingsRequest). */
export const STOCK_THRESHOLD_LIMITS = { min: 0, max: 100 } as const
export const THRESHOLD_STALE = 'Ngưỡng vừa được người khác thay đổi. Đã tải lại giá trị mới, hãy kiểm tra rồi lưu lại.'

export function thresholdText(setting: Pick<InventorySettings, 'defaultLowStockThreshold'>): string {
  return `Mặc định: ${setting.defaultLowStockThreshold} hộp`
}

/** PUT body with the version last read (the server refuses a missing or stale one); undefined when nothing changed. */
export function thresholdBody(setting: Pick<InventorySettings, 'defaultLowStockThreshold' | 'version'>, value: number): UpdateInventorySettingsBody | undefined {
  return value === setting.defaultLowStockThreshold ? undefined : { defaultLowStockThreshold: value, version: setting.version }
}

/** A 409 means someone saved in between: explained, and the caller reloads. Other errors keep their message. */
export function thresholdError(error: unknown): unknown {
  return error instanceof ApiError && error.status === 409 ? new ApiError(409, THRESHOLD_STALE) : error
}

/** The typed threshold, or the message to show beside the field. */
export function parseThreshold(raw: string): { ok: true; value: number } | { ok: false; message: string } {
  const text = raw.trim()
  if (!text) return { ok: false, message: 'Vui lòng nhập ngưỡng.' }
  if (!/^\d+$/.test(text)) return { ok: false, message: 'Ngưỡng là số nguyên số hộp, ví dụ 2.' }
  const value = Number(text)
  if (value > STOCK_THRESHOLD_LIMITS.max) return { ok: false, message: `Ngưỡng tối đa ${STOCK_THRESHOLD_LIMITS.max} hộp.` }
  return { ok: true, value }
}
