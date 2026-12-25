// Wording and errors of the machine's MQTT account panel (BE PR 199, docs/mqtt-contract). Unit-tested.
import { ApiError, errorCodeOf } from '../api/client.ts'
import type { MqttAccount } from '../api/resources.ts'
import { MACHINE_NOT_FOUND } from './machines.ts'

export type MqttAction = 'create' | 'reset' | 'delete'

export const MQTT_UNAVAILABLE = 'Máy chủ MQTT đang tắt hoặc không phản hồi nên chưa quản lý được tài khoản. Hãy thử lại sau.'
/** After no answer or a 503 the change may have gone through all the same: the panel reads the account again. */
export const MQTT_UNSURE = 'Máy chủ MQTT không phản hồi kịp nên chưa rõ thao tác đã xong chưa. Trạng thái tài khoản đã được tải lại; xem lại trước khi thử lần nữa.'
export const MQTT_EXISTS = 'Máy đã có tài khoản MQTT (có thể vừa được tạo ở nơi khác). Nếu không có mật khẩu thì đặt lại mật khẩu.'
export const MQTT_MISSING = 'Máy không còn tài khoản MQTT (có thể vừa bị xóa ở nơi khác). Trạng thái đã được tải lại.'
export const MQTT_CODE_UNUSABLE = 'Mã máy có ký tự không dùng được cho tài khoản MQTT (chỉ nhận chữ không dấu, số, “-” và “_”).'
export const PASSWORD_NOT_RETURNED = 'Đã xong nhưng không nhận được mật khẩu từ máy chủ. Hãy đặt lại mật khẩu để lấy mật khẩu mới.'

export function mqttStateText(account: Pick<MqttAccount, 'exists' | 'enabled'>): string {
  return !account.exists ? 'Chưa có tài khoản' : account.enabled ? 'Đang dùng được' : 'Đang bị tắt trên máy chủ MQTT'
}

/** Errors of creating, resetting or deleting the account, in Vietnamese. */
export function describeMqttError(error: unknown): unknown {
  if (!(error instanceof ApiError)) return error
  const code = errorCodeOf(error)
  if (error.status === 0 || error.status >= 500) return new ApiError(error.status, MQTT_UNSURE)
  if (error.status === 409) return new ApiError(409, code === 'MACHINE_CODE_NOT_USABLE' ? MQTT_CODE_UNUSABLE : MQTT_EXISTS)
  if (error.status === 404) return new ApiError(404, code === 'MQTT_ACCOUNT_NOT_FOUND' ? MQTT_MISSING : MACHINE_NOT_FOUND)
  return error
}

/** Question asked before leaving while a password is being made or is on screen; null when there is nothing to lose. */
export function passwordLeaveQuestion(pending: boolean, shown: boolean): string | null {
  if (shown) return 'Mật khẩu MQTT mới chỉ hiện lần này; rời màn hình thì không ai xem lại được. Bạn đã lưu mật khẩu chưa? Vẫn rời đi?'
  if (pending) return 'Đang tạo mật khẩu MQTT. Rời màn hình bây giờ thì không xem được mật khẩu mới và phải đặt lại. Vẫn rời đi?'
  return null
}
