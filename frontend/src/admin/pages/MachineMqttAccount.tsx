// The machine's account on the MQTT broker (BE PR 199, MACHINE_WRITE), in the kiosk tab of the machine detail: whether it
// has one, create it, reset its password, delete it. The password is answered once, when it is created or reset: it lives
// only in the dialog's state, never in storage, the URL, a toast or a log.
import { useEffect, useRef, useState } from 'react'
import { Copy, KeyRound, Plus, Trash2 } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError } from '../../api/client.ts'
import { mqttAccountApi } from '../../api/resources.ts'
import type { Machine, MqttAccountSecret } from '../../api/resources.ts'
import { AlertDialog, AlertDialogCancel, AlertDialogContent, AlertDialogDescription, AlertDialogFooter, AlertDialogTitle } from '../../components/ui/alert-dialog.tsx'
import { Button } from '../../components/ui/button.tsx'
import { FormField } from '../../components/ui/form-field.tsx'
import { Input } from '../../components/ui/input.tsx'
import { setLeaveGuard } from '../../lib/router.ts'
import { ConfirmDialog, useDialog } from '../kit.tsx'
import { MQTT_UNAVAILABLE, PASSWORD_NOT_RETURNED, describeMqttError, mqttStateText, passwordLeaveQuestion } from '../mqtt-account.ts'
import type { MqttAction } from '../mqtt-account.ts'
import { useReturnFocus } from '../return-focus.ts'
import { errorMessage, useApi } from '../useApi.ts'

const PANEL = 'mt-6 mb-5 min-w-0 rounded-card border bg-card p-5 shadow-card max-[680px]:p-4'
const WARNING = 'rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3 py-2 text-status-warning-foreground'

export function MqttAccountPanel({ machine }: { machine: Machine }) {
  const state = useApi(signal => mqttAccountApi.get(machine.id, signal), `${machine.id}|mqtt`)
  const dialog = useDialog<MqttAction>()
  const account = state.data
  const unavailable = state.error instanceof ApiError && state.error.status === 503
  return <section aria-labelledby="mqtt-title" className={PANEL}>
    <div className="flex flex-wrap items-end justify-between gap-3">
      <h2 id="mqtt-title" className="text-base font-semibold">Tài khoản MQTT của máy</h2>
      {account && <div className="flex flex-wrap gap-2">
        {account.exists ? <>
          <Button type="button" variant="outline" data-focus-key="mqtt-reset" onClick={() => dialog.open('reset')}><KeyRound aria-hidden="true" />Đặt lại mật khẩu</Button>
          <Button type="button" variant="destructive-outline" data-focus-key="mqtt-delete" onClick={() => dialog.open('delete')}><Trash2 aria-hidden="true" />Xóa tài khoản</Button>
        </> : <Button type="button" data-focus-key="mqtt-create" onClick={() => dialog.open('create')}><Plus aria-hidden="true" />Tạo tài khoản MQTT</Button>}
      </div>}
    </div>
    {state.error && !account ? <div role="alert" className="mt-3 flex flex-wrap items-center gap-3 text-sm">
      <p className="min-w-0 flex-1">{unavailable ? MQTT_UNAVAILABLE : errorMessage(state.error)}</p>
      <Button type="button" size="sm" variant="outline" onClick={state.reload}>Thử lại</Button>
    </div>
      : !account ? <p role="status" className="mt-3 text-sm text-muted-foreground">Đang tải tài khoản MQTT…</p>
        : <dl className="mt-4 flex flex-wrap gap-x-10 gap-y-3 text-sm">
          <div className="grid gap-1"><dt className="text-xs text-muted-foreground">Trạng thái</dt><dd className="font-medium">{mqttStateText(account)}</dd></div>
          <div className="grid gap-1"><dt className="text-xs text-muted-foreground">Tên đăng nhập</dt><dd className="font-mono text-[13px]">{account.username}</dd></div>
        </dl>}
    {(dialog.value === 'create' || dialog.value === 'reset') && <PasswordDialog machine={machine} action={dialog.value} close={dialog.close} changed={state.reload} />}
    {dialog.value === 'delete' && <ConfirmDialog title={`Xóa tài khoản MQTT của máy ${machine.code}?`} confirmLabel="Xóa tài khoản" danger close={dialog.close}
      successMessage="Đã xóa tài khoản MQTT" successDescription={`Máy ${machine.code} không kết nối được cho tới khi có tài khoản mới.`}
      message={<p>Máy <strong className="font-medium text-foreground">{machine.code}</strong> bị ngắt kết nối ngay và không bán được cho tới khi tạo tài khoản mới và nhập mật khẩu mới trên máy. Mật khẩu cũ không lấy lại được.</p>}
      onConfirm={async () => {
        try { await mqttAccountApi.remove(machine.id) } catch (error) { state.reload(); throw describeMqttError(error) }
        state.reload()
      }} />}
  </section>
}

/** Create the account or reset its password: a confirmation, then the username and password once with copy buttons. */
function PasswordDialog({ machine, action, close, changed }: { machine: Machine; action: 'create' | 'reset'; close: () => void; changed: () => void }) {
  const [secret, setSecret] = useState<MqttAccountSecret | null>(null)
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  const [copied, setCopied] = useState<'' | 'ok' | 'fail'>('')
  const copyRef = useRef<HTMLButtonElement>(null)
  const passwordRef = useRef<HTMLInputElement>(null)
  const { onCloseAutoFocus } = useReturnFocus()
  const shown = !!secret
  const reset = action === 'reset'
  useEffect(() => { if (shown) copyRef.current?.focus() }, [shown])
  const leaveQuestion = passwordLeaveQuestion(pending, shown)
  useEffect(() => {
    if (!leaveQuestion) return
    const onBeforeUnload = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = '' }
    window.addEventListener('beforeunload', onBeforeUnload)
    const removeGuard = setLeaveGuard(() => window.confirm(leaveQuestion))
    return () => { removeGuard(); window.removeEventListener('beforeunload', onBeforeUnload) }
  }, [leaveQuestion])

  async function run() {
    if (pending) return
    setPending(true); setFailure('')
    try {
      const result = await (reset ? mqttAccountApi.resetPassword(machine.id) : mqttAccountApi.create(machine.id))
      if (result?.password) setSecret(result); else setFailure(PASSWORD_NOT_RETURNED)
    } catch (error) {
      setFailure(errorMessage(describeMqttError(error)))
    } finally { setPending(false); changed() }
  }
  async function copy() {
    try { await navigator.clipboard.writeText(secret?.password ?? ''); setCopied('ok') } catch {
      // Clipboard refused: select the password so Ctrl+C works.
      passwordRef.current?.focus()
      passwordRef.current?.select()
      setCopied('fail')
    }
  }
  function finish() {
    setSecret(null)
    close()
    toast.success(reset ? 'Đã đặt lại mật khẩu MQTT' : 'Đã tạo tài khoản MQTT', { description: `Máy ${machine.code}` })
  }

  return <AlertDialog open onOpenChange={open => { if (!open && !pending && !shown) close() }}>
    <AlertDialogContent aria-busy={pending} className="max-w-lg" onCloseAutoFocus={onCloseAutoFocus}
      onEscapeKeyDown={event => { if (pending || shown) event.preventDefault() }}>
      {!secret ? <>
        <AlertDialogTitle>{reset ? `Đặt lại mật khẩu MQTT của máy ${machine.code}?` : `Tạo tài khoản MQTT cho máy ${machine.code}?`}</AlertDialogTitle>
        <AlertDialogDescription asChild><div className="grid gap-2">
          {reset && <p className={WARNING}>Máy bị ngắt kết nối ngay và không bán được cho tới khi nhập mật khẩu mới trên máy.</p>}
          <p>Hệ thống tự tạo mật khẩu và chỉ hiện một lần. Chuẩn bị sẵn để nhập vào phần cài đặt MQTT trên máy.</p>
        </div></AlertDialogDescription>
        {failure && <p className="my-1! rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-destructive" role="alert">{failure}</p>}
        <AlertDialogFooter>
          <AlertDialogCancel disabled={pending}>{failure ? 'Đóng' : 'Hủy'}</AlertDialogCancel>
          <Button type="button" variant={reset ? 'destructive' : 'default'} disabled={pending} onClick={run}>
            {pending ? 'Đang xử lý…' : reset ? 'Đặt lại mật khẩu' : 'Tạo tài khoản'}</Button>
        </AlertDialogFooter>
      </> : <>
        <AlertDialogTitle>{reset ? 'Mật khẩu MQTT mới' : 'Tài khoản MQTT'} của máy {machine.code}</AlertDialogTitle>
        <AlertDialogDescription asChild><p className={`${WARNING} font-medium`}>Lưu mật khẩu ngay. Mật khẩu chỉ hiện lần này; mất thì phải đặt lại mật khẩu.</p></AlertDialogDescription>
        <FormField label="Tên đăng nhập"><Input value={secret.username} readOnly className="font-mono" /></FormField>
        <FormField label="Mật khẩu"><Input ref={passwordRef} value={secret.password} readOnly spellCheck={false} autoComplete="off" className="font-mono" onFocus={event => event.currentTarget.select()} /></FormField>
        <div className="flex flex-wrap items-center gap-3">
          <Button ref={copyRef} type="button" onClick={copy}><Copy aria-hidden="true" />Sao chép mật khẩu</Button>
          <span role="status" className="text-[13px] text-muted-foreground">
            {copied === 'ok' ? 'Đã sao chép vào bộ nhớ tạm.' : copied === 'fail' ? 'Không tự sao chép được; mật khẩu đã được bôi đen, nhấn Ctrl+C để sao chép.' : ''}</span>
        </div>
        <AlertDialogFooter><Button type="button" variant="outline" onClick={finish}>Tôi đã lưu mật khẩu, đóng</Button></AlertDialogFooter>
      </>}
    </AlertDialogContent>
  </AlertDialog>
}
