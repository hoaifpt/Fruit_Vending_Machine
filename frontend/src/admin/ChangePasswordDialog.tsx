// "Đổi mật khẩu" of the account menu (BE #141). On success the backend signs out every other session and answers a new
// token pair for this one, which replaces the stored session; the user stays signed in here.
import { useState } from 'react'
import { authApi } from '../api/resources.ts'
import { renewSession } from '../api/session.ts'
import { PasswordInput } from '../components/ui/password-input'
import { describePasswordFailure, PASSWORD_HINT, validateNewPassword } from '../features/auth/password.ts'
import type { PasswordErrors, PasswordField } from '../features/auth/password.ts'
import { ValidationError } from './form-error.ts'
import { Field, FormDialog } from './kit.tsx'

export function ChangePasswordDialog({ close }: { close: () => void }) {
  const [values, setValues] = useState<Record<PasswordField, string>>({ currentPassword: '', newPassword: '', confirmNewPassword: '' })
  const [errors, setErrors] = useState<PasswordErrors>({})
  const set = (field: PasswordField) => (event: { target: { value: string } }) => {
    setValues(previous => ({ ...previous, [field]: event.target.value }))
    setErrors(previous => (previous[field] ? { ...previous, [field]: undefined } : previous))
  }
  async function submit() {
    const checked = validateNewPassword(values.newPassword, values.confirmNewPassword, values.currentPassword)
    if (Object.keys(checked).length) { setErrors(checked); throw new ValidationError(checked as Record<string, string>) }
    try {
      const pair = await authApi.changePassword(values)
      renewSession(pair.accessToken, pair)
    } catch (error) {
      const failure = describePasswordFailure(error, 'change')
      if (Object.keys(failure.fieldErrors).length) { setErrors(failure.fieldErrors); throw new ValidationError(failure.fieldErrors as Record<string, string>) }
      throw new Error(failure.message)
    }
  }
  return <FormDialog title="Đổi mật khẩu" submitLabel="Đổi mật khẩu" close={close} onSubmit={submit}>
    <p className="mb-4! text-sm text-muted-foreground">Sau khi đổi, các thiết bị khác đang đăng nhập tài khoản này sẽ bị đăng xuất; thiết bị này vẫn đăng nhập. Hệ thống gửi email báo mật khẩu đã đổi.</p>
    <Field label="Mật khẩu hiện tại" error={errors.currentPassword}>
      <PasswordInput name="currentPassword" autoComplete="current-password" value={values.currentPassword} onChange={set('currentPassword')} aria-invalid={!!errors.currentPassword || undefined} />
    </Field>
    <Field label="Mật khẩu mới" error={errors.newPassword} hint={PASSWORD_HINT}>
      <PasswordInput name="newPassword" autoComplete="new-password" value={values.newPassword} onChange={set('newPassword')} aria-invalid={!!errors.newPassword || undefined} />
    </Field>
    <Field label="Nhập lại mật khẩu mới" error={errors.confirmNewPassword}>
      <PasswordInput name="confirmNewPassword" autoComplete="new-password" value={values.confirmNewPassword} onChange={set('confirmNewPassword')} aria-invalid={!!errors.confirmNewPassword || undefined} />
    </Field>
  </FormDialog>
}
