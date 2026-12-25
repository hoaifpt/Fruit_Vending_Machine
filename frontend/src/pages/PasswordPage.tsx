// Forgot / reset password (BE #143). `/forgot-password` asks for a link by email (the answer never says whether the
// account exists). `/reset-password?token=…` is the link of that email: the token is read once and removed from the
// address bar (history, Referer), checked with /auth/reset-password/verify, then the new password is set. Nobody is
// signed in afterwards: the page sends the user to the login page.
import { ArrowLeft, CircleAlert, CircleCheck, LoaderCircle } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { authApi } from '../api/resources'
import { Button } from '../components/ui/button'
import { FormField } from '../components/ui/form-field'
import { Input } from '../components/ui/input'
import { PasswordInput } from '../components/ui/password-input'
import { describePasswordFailure, FORGOT_SENT, forgotFailureText, PASSWORD_HINT, RESET_LINK_INVALID, takeResetToken, validateNewPassword, validateResetEmail } from '../features/auth/password'
import type { PasswordErrors } from '../features/auth/password'
import { navigate, useLocation } from '../lib/router'
import { FORGOT_PASSWORD_PATH, RESET_PASSWORD_PATH } from '../routing'

const CONTROL = 'h-12 rounded-xl px-4 text-base'
const FIELD = 'gap-2 [&>label]:text-[15px] [&>label]:font-semibold'

function Shell({ title, intro, children }: { title: string; intro?: ReactNode; children: ReactNode }) {
  return <main className="grid min-h-svh place-items-center bg-background px-4 py-10 text-foreground">
    <section aria-labelledby="password-title" className="w-full max-w-[440px] rounded-panel border border-border bg-card p-6 shadow-card sm:p-8">
      <a href="/login" onClick={event => { event.preventDefault(); navigate('/login') }}
        className="mb-6 inline-flex min-h-11 items-center gap-1.5 rounded-sm text-sm text-muted-foreground underline-offset-4 hover:text-foreground hover:underline">
        <ArrowLeft className="size-4" aria-hidden="true" />Về trang đăng nhập
      </a>
      <h1 id="password-title" className="text-[28px] leading-tight font-extrabold tracking-[-0.5px]">{title}</h1>
      {intro && <p className="pt-2 pb-6 text-[15px] leading-normal text-muted-foreground">{intro}</p>}
      {children}
    </section>
  </main>
}

function Alert({ tone, children }: { tone: 'error' | 'success'; children: ReactNode }) {
  const Icon = tone === 'error' ? CircleAlert : CircleCheck
  return <div role={tone === 'error' ? 'alert' : 'status'} tabIndex={-1}
    className={`flex gap-3 rounded-lg border px-4 py-3.5 text-sm leading-normal ${tone === 'error' ? 'border-destructive bg-status-danger text-status-danger-foreground' : 'border-primary/30 bg-status-success text-status-success-foreground'}`}>
    <Icon className="mt-0.5 size-4 shrink-0" aria-hidden="true" /><span>{children}</span>
  </div>
}

function ForgotPassword() {
  const [email, setEmail] = useState('')
  const [error, setError] = useState<string>()
  const [failure, setFailure] = useState('')
  const [sent, setSent] = useState(false)
  const [pending, setPending] = useState(false)
  const emailRef = useRef<HTMLInputElement>(null)
  useEffect(() => emailRef.current?.focus({ preventScroll: true }), [])
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (pending) return
    const invalid = validateResetEmail(email)
    setError(invalid); setFailure('')
    if (invalid) { emailRef.current?.focus(); return }
    setPending(true)
    try { await authApi.forgotPassword({ email: email.trim() }); setSent(true) } catch (caught) { setFailure(forgotFailureText(caught)) } finally { setPending(false) }
  }
  return <Shell title="Quên mật khẩu" intro="Nhập email của tài khoản. Hệ thống gửi một liên kết để đặt mật khẩu mới.">
    {sent
      ? <div className="flex flex-col gap-4">
        <Alert tone="success">{FORGOT_SENT}</Alert>
        <Button type="button" variant="outline" className="h-11" onClick={() => { setSent(false) }}>Gửi lại liên kết</Button>
      </div>
      : <form onSubmit={submit} noValidate aria-busy={pending} className="flex flex-col gap-5">
        <FormField label="Email" required error={error} className={FIELD}>
          <Input ref={emailRef} type="email" inputMode="email" autoComplete="username" autoCapitalize="none" spellCheck={false}
            placeholder="Nhập email" value={email} readOnly={pending} className={CONTROL}
            onChange={event => { setEmail(event.target.value); setError(undefined); setFailure('') }} />
        </FormField>
        {failure && <Alert tone="error">{failure}</Alert>}
        <Button type="submit" disabled={pending} className="h-12 gap-2 rounded-full text-base">
          {pending && <LoaderCircle className="size-5 animate-spin motion-reduce:animate-none" aria-hidden="true" />}
          {pending ? 'Đang gửi…' : 'Gửi liên kết đặt lại'}
        </Button>
      </form>}
  </Shell>
}

type ResetState = 'checking' | 'ready' | 'invalid' | 'done' | 'error'

function ResetPassword() {
  // Read once, then dropped from the address bar so it is not kept in history or sent as Referer.
  const [token] = useState(() => takeResetToken(window.location.search))
  const [state, setState] = useState<ResetState>(token ? 'checking' : 'invalid')
  const [checkFailure, setCheckFailure] = useState('')
  const [password, setPassword] = useState('')
  const [confirm, setConfirm] = useState('')
  const [errors, setErrors] = useState<PasswordErrors>({})
  const [failure, setFailure] = useState('')
  const [pending, setPending] = useState(false)
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    if (window.location.search) window.history.replaceState(null, '', RESET_PASSWORD_PATH)
  }, [])
  useEffect(() => {
    if (!token) return
    const controller = new AbortController()
    authApi.verifyResetToken(token).then(() => { if (!controller.signal.aborted) setState('ready') }, error => {
      if (controller.signal.aborted) return
      const failure = describePasswordFailure(error, 'reset')
      if (failure.message === RESET_LINK_INVALID) setState('invalid')
      else { setCheckFailure(failure.message); setState('error') }
    })
    return () => controller.abort()
  }, [token, attempt])
  async function submit(event: FormEvent) {
    event.preventDefault()
    if (pending) return
    const checked = validateNewPassword(password, confirm)
    setErrors(checked); setFailure('')
    if (Object.keys(checked).length) return
    setPending(true)
    try {
      await authApi.resetPassword({ token, newPassword: password, confirmNewPassword: confirm })
      setPassword(''); setConfirm('')
      setState('done')
    } catch (error) {
      const failure = describePasswordFailure(error, 'reset')
      if (failure.message === RESET_LINK_INVALID) { setState('invalid'); return }
      setErrors(failure.fieldErrors); setFailure(failure.message)
    } finally { setPending(false) }
  }
  if (state === 'checking') return <Shell title="Đặt lại mật khẩu"><p role="status" className="flex items-center gap-2 pt-4 text-muted-foreground"><LoaderCircle className="size-4 animate-spin motion-reduce:animate-none" aria-hidden="true" />Đang kiểm tra liên kết…</p></Shell>
  if (state === 'invalid') return <Shell title="Liên kết không dùng được">
    <div className="flex flex-col gap-4 pt-4">
      <Alert tone="error">{token ? RESET_LINK_INVALID : 'Liên kết đặt lại mật khẩu thiếu mã hoặc không đúng. Mở lại liên kết trong email, hoặc gửi yêu cầu mới.'}</Alert>
      <Button type="button" className="h-11" onClick={() => navigate(FORGOT_PASSWORD_PATH)}>Gửi yêu cầu mới</Button>
    </div>
  </Shell>
  if (state === 'error') return <Shell title="Đặt lại mật khẩu">
    <div className="flex flex-col gap-4 pt-4">
      <Alert tone="error">{checkFailure}</Alert>
      <Button type="button" variant="outline" className="h-11" onClick={() => { setState('checking'); setAttempt(value => value + 1) }}>Thử lại</Button>
    </div>
  </Shell>
  if (state === 'done') return <Shell title="Đã đặt mật khẩu mới">
    <div className="flex flex-col gap-4 pt-4">
      <Alert tone="success">Mật khẩu đã được đổi. Mọi phiên đăng nhập cũ của tài khoản đã kết thúc; đăng nhập lại bằng mật khẩu mới.</Alert>
      <Button type="button" className="h-11" onClick={() => navigate('/login', { replace: true })}>Đến trang đăng nhập</Button>
    </div>
  </Shell>
  return <Shell title="Đặt mật khẩu mới" intro="Liên kết dùng được một lần. Sau khi đặt, mọi phiên đăng nhập cũ của tài khoản sẽ kết thúc.">
    <form onSubmit={submit} noValidate aria-busy={pending} className="flex flex-col gap-5">
      <FormField label="Mật khẩu mới" required error={errors.newPassword} hint={PASSWORD_HINT} className={FIELD}>
        <PasswordInput autoComplete="new-password" autoFocus value={password} readOnly={pending} className={CONTROL}
          aria-invalid={!!errors.newPassword || undefined}
          onChange={event => { setPassword(event.target.value); setErrors(previous => ({ ...previous, newPassword: undefined })); setFailure('') }} />
      </FormField>
      <FormField label="Nhập lại mật khẩu mới" required error={errors.confirmNewPassword} className={FIELD}>
        <PasswordInput autoComplete="new-password" value={confirm} readOnly={pending} className={CONTROL}
          aria-invalid={!!errors.confirmNewPassword || undefined}
          onChange={event => { setConfirm(event.target.value); setErrors(previous => ({ ...previous, confirmNewPassword: undefined })); setFailure('') }} />
      </FormField>
      {failure && <Alert tone="error">{failure}</Alert>}
      <Button type="submit" disabled={pending} className="h-12 gap-2 rounded-full text-base">
        {pending && <LoaderCircle className="size-5 animate-spin motion-reduce:animate-none" aria-hidden="true" />}
        {pending ? 'Đang lưu…' : 'Đặt mật khẩu mới'}
      </Button>
    </form>
  </Shell>
}

function PasswordPage() {
  const { pathname } = useLocation()
  return pathname.replace(/\/+$/, '') === RESET_PASSWORD_PATH ? <ResetPassword /> : <ForgotPassword />
}
export default PasswordPage
