// Change password (BE #141) and forgot / reset password (BE #143): checks before sending and the Vietnamese text of
// every answer. Passwords are never trimmed, logged or kept after the form closes.
import { ApiError, errorCodeOf } from '../../api/client.ts'

/** Shared policy of the backend (PASSWORD_MIN_LENGTH, default 12) and the 72 UTF-8 bytes of bcrypt. */
export const PASSWORD_MIN_LENGTH = 12
export const PASSWORD_MAX_BYTES = 72
const EMAIL_SHAPE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/

export type PasswordField = 'currentPassword' | 'newPassword' | 'confirmNewPassword'
export type PasswordErrors = Partial<Record<PasswordField, string>>

export const PASSWORD_HINT = `Ít nhất ${PASSWORD_MIN_LENGTH} ký tự, tối đa ${PASSWORD_MAX_BYTES} byte (chữ có dấu tính 2–3 byte).`

const bytes = (value: string) => new TextEncoder().encode(value).length

/** The new password and its copy; `current` only for change-password (the new one must differ). */
export function validateNewPassword(newPassword: string, confirm: string, current?: string): PasswordErrors {
  const errors: PasswordErrors = {}
  if (current !== undefined && !current) errors.currentPassword = 'Nhập mật khẩu hiện tại.'
  if (!newPassword) errors.newPassword = 'Nhập mật khẩu mới.'
  else if ([...newPassword].length < PASSWORD_MIN_LENGTH) errors.newPassword = `Mật khẩu mới cần ít nhất ${PASSWORD_MIN_LENGTH} ký tự.`
  else if (bytes(newPassword) > PASSWORD_MAX_BYTES) errors.newPassword = `Mật khẩu mới dài quá ${PASSWORD_MAX_BYTES} byte. Bớt vài ký tự (chữ có dấu tính 2–3 byte).`
  else if (current && newPassword === current) errors.newPassword = 'Mật khẩu mới phải khác mật khẩu hiện tại.'
  if (!confirm) errors.confirmNewPassword = 'Nhập lại mật khẩu mới.'
  else if (newPassword && confirm !== newPassword) errors.confirmNewPassword = 'Hai mật khẩu mới chưa khớp nhau.'
  return errors
}

const FIELD_TEXT: Record<string, string> = {
  CURRENT_PASSWORD_WRONG: 'Mật khẩu hiện tại không đúng.',
  PASSWORD_MISMATCH: 'Hai mật khẩu mới chưa khớp nhau.',
  PASSWORD_UNCHANGED: 'Mật khẩu mới phải khác mật khẩu hiện tại.',
  PASSWORD_POLICY: `Mật khẩu mới chưa đạt yêu cầu: ${PASSWORD_HINT}`,
  REQUIRED: 'Trường này bắt buộc.',
  TOO_LONG: `Mật khẩu dài quá ${PASSWORD_MAX_BYTES} byte.`,
}
/** What a field shows for a server field error: by its code (#147), else by the field. */
function fieldText(field: PasswordField, code: string | undefined): string {
  if (code && FIELD_TEXT[code]) return FIELD_TEXT[code]
  if (field === 'currentPassword') return FIELD_TEXT.CURRENT_PASSWORD_WRONG
  if (field === 'confirmNewPassword') return FIELD_TEXT.PASSWORD_MISMATCH
  return FIELD_TEXT.PASSWORD_POLICY
}

export interface PasswordFailure { message: string; fieldErrors: PasswordErrors }

function waitText(error: ApiError): string {
  const seconds = error.retryAfterSeconds
  if (!seconds) return 'một lúc'
  return seconds < 90 ? `${seconds} giây` : `${Math.ceil(seconds / 60)} phút`
}

/** A failed change-password or reset-password call, as the form shows it. */
export function describePasswordFailure(error: unknown, action: 'change' | 'reset'): PasswordFailure {
  if (!(error instanceof ApiError)) return { message: error instanceof Error ? error.message : 'Không đổi được mật khẩu. Vui lòng thử lại.', fieldErrors: {} }
  const code = errorCodeOf(error)
  if (code === 'INVALID_RESET_TOKEN') return { message: RESET_LINK_INVALID, fieldErrors: {} }
  if (error.status === 429) {
    return {
      message: action === 'change'
        ? `Bạn đã nhập sai mật khẩu hiện tại quá nhiều lần. Chờ ${waitText(error)} rồi thử lại.`
        : `Có quá nhiều yêu cầu đặt lại mật khẩu. Chờ ${waitText(error)} rồi thử lại.`,
      fieldErrors: {},
    }
  }
  if (error.status === 400) {
    const fieldErrors: PasswordErrors = {}
    for (const field of ['currentPassword', 'newPassword', 'confirmNewPassword'] as const) {
      if (error.fieldErrors[field] !== undefined) fieldErrors[field] = fieldText(field, error.fieldCodes[field])
    }
    if (Object.keys(fieldErrors).length) return { message: '', fieldErrors }
    return { message: 'Thông tin gửi lên chưa hợp lệ. Kiểm tra lại các ô rồi thử lại.', fieldErrors: {} }
  }
  if (error.status === 401 && action === 'change') return { message: 'Phiên đăng nhập đã hết hạn. Đăng nhập lại rồi đổi mật khẩu.', fieldErrors: {} }
  return { message: error.message || 'Không đổi được mật khẩu. Vui lòng thử lại.', fieldErrors: {} }
}

export const RESET_LINK_INVALID = 'Liên kết đặt lại mật khẩu không còn dùng được: đã hết hạn (liên kết tự yêu cầu dùng được 15 phút, liên kết quản trị viên gửi dùng được 24 giờ), đã dùng, hoặc đã có liên kết mới hơn. Gửi lại yêu cầu để nhận liên kết mới.'

/** Forgot-password form: only the email shape is checked here. */
export function validateResetEmail(email: string): string | undefined {
  const value = email.trim()
  if (!value) return 'Nhập email của tài khoản.'
  if (value.length > 254 || !EMAIL_SHAPE.test(value)) return 'Email chưa đúng định dạng. Kiểm tra lại, ví dụ ten@congty.vn.'
  return undefined
}

/** The same answer for every email (the backend never says whether the account exists). */
export const FORGOT_SENT = 'Nếu email này có tài khoản đang hoạt động, hệ thống đã gửi một liên kết đặt lại mật khẩu. Liên kết dùng được một lần trong 15 phút; xem cả hộp thư rác.'

export function forgotFailureText(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 429) return `Bạn đã gửi quá nhiều yêu cầu. Chờ ${waitText(error)} rồi thử lại.`
    if (error.status === 400) return 'Email chưa đúng định dạng. Kiểm tra lại, ví dụ ten@congty.vn.'
    return error.message
  }
  return 'Không gửi được yêu cầu. Vui lòng thử lại.'
}

/** The reset token of the address bar (`?token=…`); read once, then removed from the URL (never kept in history). */
export function takeResetToken(search: string): string {
  const token = new URLSearchParams(search).get('token')?.trim() ?? ''
  return /^[A-Za-z0-9_-]{16,128}$/.test(token) ? token : ''
}
