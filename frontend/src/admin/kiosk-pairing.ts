// Rules of kiosk pairing in the "Khóa kiosk" tab of the machine detail (backend #78, docs/kiosk-setup.md), free of React
// so they are unit-tested: how a pairing code is shown, how long it is still valid, the Vietnamese wording of the
// history statuses, of how a key was issued, and of the backend's English errors (409 MACHINE_INACTIVE on create,
// 409 PAIRING_CODE_CLOSED on cancel). Contract: api-contract/api.yaml (createKioskPairingCode, listKioskPairingCodes,
// cancelKioskPairingCode, KioskCredentialResponse.issuedVia / deviceLabel / lastUsedAt).
import { ApiError, hasErrorCode } from '../api/client.ts'
import type { PairingCode } from '../api/resources.ts'
import { MACHINE_NOT_FOUND } from './machines.ts'

/** Crockford base32 of KioskPairingService (no I, L, O, U). */
export const PAIRING_ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ'
export const PAIRING_STATUSES = ['OPEN', 'USED', 'CANCELLED', 'EXPIRED'] as const
export type PairingStatus = (typeof PAIRING_STATUSES)[number]

/**
 * A code as the screen shows it, `K7QF-2M9A`: upper case, spaces/dashes dropped, then grouped by four. The server
 * already sends it this way; this only guards the display (a code without a dash, lower case). Anything that is not
 * 8 characters is shown as received.
 */
export function formatPairingCode(code: string | null | undefined): string {
  const raw = (code ?? '').toUpperCase().replace(/[\s-]/g, '')
  return raw.length === 8 ? `${raw.slice(0, 4)}-${raw.slice(4)}` : (code ?? '').trim()
}

/** The characters of a code one by one, for a screen reader (“K 7 Q F, 2 M 9 A”) so 0/O and 1/I are not misheard. */
export function spellPairingCode(code: string): string {
  return formatPairingCode(code).split('-').map(part => part.split('').join(' ')).join(', ')
}

/**
 * The code that can still be typed on a tablet (at most one per machine): OPEN on the server and, when `now` (server
 * clock) is given, not past its expiry yet.
 */
export function openPairingCode(codes: readonly PairingCode[] | undefined, now?: number): PairingCode | undefined {
  return codes?.find(code => code.status === 'OPEN' && (now === undefined || Date.parse(code.expiresAt ?? '') > now))
}

/** Milliseconds left before `expiresAt` (0 when passed or unreadable). */
export function remainingMs(expiresAt: string | null | undefined, now: number): number {
  const at = Date.parse(expiresAt ?? '')
  return Number.isNaN(at) ? 0 : Math.max(0, at - now)
}

/** Count-down shown next to the code: `09:41`, rounded up so it never shows 00:00 while the code still works. */
export function countdown(ms: number): string {
  const seconds = Math.max(0, Math.ceil(ms / 1000))
  return `${String(Math.floor(seconds / 60)).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`
}

/** Spoken form of the time left, for the live region (announced at most once a minute by the screen). */
export function remainingText(ms: number): string {
  if (ms <= 0) return 'Mã đã hết hạn.'
  const minutes = Math.ceil(ms / 60_000)
  return minutes <= 1 ? 'Còn dưới 1 phút.' : `Còn khoảng ${minutes} phút.`
}

/** How a key was issued (KioskCredentialResponse.issuedVia; keys from before #78 are ADMIN). */
export function issuedViaLabel(issuedVia: string | null | undefined): string {
  if (issuedVia === 'PAIRING') return 'Ghép bằng mã'
  if (issuedVia === 'ADMIN') return 'Quản trị viên cấp'
  return '—'
}

/** Name of the person behind a user id: the users list when it could be read, “Bạn” for oneself, else a short id. */
export function personLabel(userId: string | null | undefined, names: Readonly<Record<string, string>>, selfId?: string | null): string {
  if (!userId) return '—'
  if (names[userId]) return names[userId]
  if (selfId && userId === selfId) return 'Bạn'
  return `Tài khoản ${userId.slice(0, 8)}`
}

export const PAIRING_MACHINE_INACTIVE = 'Máy đang Ngừng hoạt động nên không tạo được mã ghép. Chuyển máy sang Hoạt động hoặc Bảo trì ở tab Tổng quan rồi tạo lại.'
export const PAIRING_CLOSED = 'Mã ghép này đã được dùng hoặc đã bị hủy trước đó nên không hủy được nữa. Danh sách mã đã được tải lại.'
export const PAIRING_NOT_FOUND = 'Không tìm thấy mã ghép này nữa. Danh sách mã đã được tải lại.'
export const PAIRING_NO_CODE = 'Máy chủ đã tạo mã nhưng không gửi mã về nên không hiển thị được. Hãy tạo mã mới; mã vừa tạo sẽ bị hủy.'

/**
 * Errors of creating or cancelling a code in Vietnamese. The backend starts its 409 messages with the code
 * (`MACHINE_INACTIVE: …`, `PAIRING_CODE_CLOSED: …`); 401/403/5xx keep the client's generic wording.
 */
export function describePairingError(error: unknown, action: 'create' | 'cancel'): unknown {
  if (!(error instanceof ApiError)) return error
  if (error.status === 409) {
    if (hasErrorCode(error, 'MACHINE_INACTIVE') || action === 'create') return new ApiError(409, PAIRING_MACHINE_INACTIVE)
    return new ApiError(409, PAIRING_CLOSED)
  }
  if (error.status === 404) return new ApiError(404, action === 'create' ? MACHINE_NOT_FOUND : PAIRING_NOT_FOUND)
  return error
}
