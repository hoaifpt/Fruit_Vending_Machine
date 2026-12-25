// BE #160: an administrator reset this account's password to a temporary one. Until it is changed the backend answers
// 403 PASSWORD_CHANGE_REQUIRED to every call except change-password, me, logout and refresh, so this screen replaces
// every other one. The change answers a new token pair; the session then goes on as usual.
import { useState } from 'react'
import type { FormEvent } from 'react'
import { toast } from 'sonner'
import { authApi } from '../api/resources.ts'
import { startSession } from '../api/session.ts'
import { Button } from '../components/ui/button.tsx'
import { PasswordInput } from '../components/ui/password-input'
import { describePasswordFailure, PASSWORD_HINT, validateNewPassword } from '../features/auth/password.ts'
import type { PasswordErrors, PasswordField } from '../features/auth/password.ts'
import { Field } from './kit.tsx'

export function ForcedPasswordChange({ email, onLogout }: { email: string; onLogout: () => void }) {
  const [values, setValues] = useState<Record<PasswordField, string>>({ currentPassword: '', newPassword: '', confirmNewPassword: '' })
  const [errors, setErrors] = useState<PasswordErrors>({})
  const [message, setMessage] = useState('')
  const [pending, setPending] = useState(false)
  const set = (field: PasswordField) => (event: { target: { value: string } }) => {
    setValues(previous => ({ ...previous, [field]: event.target.value }))
    setErrors(previous => (previous[field] ? { ...previous, [field]: undefined } : previous))
    setMessage('')
  }
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (pending) return
    const checked = validateNewPassword(values.newPassword, values.confirmNewPassword, values.currentPassword)
    if (Object.keys(checked).length) { setErrors(checked); return }
    setPending(true); setMessage('')
    try {
      const pair = await authApi.changePassword(values)
      startSession(pair.accessToken, { ...pair, mustChangePassword: false })
      toast.success('Đã đổi mật khẩu')
    } catch (error) {
      const failure = describePasswordFailure(error, 'change')
      setErrors(failure.fieldErrors); setMessage(failure.message)
      setPending(false)
    }
  }
  return <section className="mx-auto max-w-md py-6" aria-labelledby="forced-password-title">
    <h1 id="forced-password-title" className="mb-2!">Đặt mật khẩu mới</h1>
    <p className="mb-5! text-sm text-muted-foreground">Quản trị viên đã đặt lại mật khẩu của <span className="font-medium text-foreground">{email}</span>. Nhập mật khẩu tạm thời rồi đặt mật khẩu mới để tiếp tục làm việc.</p>
    <form onSubmit={submit} noValidate aria-busy={pending} className="rounded-panel border bg-card p-6 shadow-card">
      <Field label="Mật khẩu tạm thời" error={errors.currentPassword}>
        <PasswordInput name="currentPassword" autoComplete="current-password" autoFocus value={values.currentPassword} onChange={set('currentPassword')} aria-invalid={!!errors.currentPassword || undefined} />
      </Field>
      <Field label="Mật khẩu mới" error={errors.newPassword} hint={PASSWORD_HINT}>
        <PasswordInput name="newPassword" autoComplete="new-password" value={values.newPassword} onChange={set('newPassword')} aria-invalid={!!errors.newPassword || undefined} />
      </Field>
      <Field label="Nhập lại mật khẩu mới" error={errors.confirmNewPassword}>
        <PasswordInput name="confirmNewPassword" autoComplete="new-password" value={values.confirmNewPassword} onChange={set('confirmNewPassword')} aria-invalid={!!errors.confirmNewPassword || undefined} />
      </Field>
      {message && <p className="my-3.5! rounded-xl border border-destructive/30 bg-status-danger px-3.5 py-2.5 text-status-danger-foreground" role="alert">{message}</p>}
      <div className="mt-4 flex justify-end gap-2">
        <Button type="button" variant="outline" disabled={pending} onClick={onLogout}>Đăng xuất</Button>
        <Button type="submit" disabled={pending}>{pending ? 'Đang xử lý…' : 'Đổi mật khẩu'}</Button>
      </div>
    </form>
  </section>
}
