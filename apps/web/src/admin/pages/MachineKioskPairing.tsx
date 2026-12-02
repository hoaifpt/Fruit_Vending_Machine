// "Ghép kiosk bằng mã" panel of the machine's "Khóa kiosk" tab (backend #78, docs/kiosk-setup.md), for
// KIOSK_PAIRING_MANAGE (ADMIN by default). Create a one-time code (8 characters shown as XXXX-XXXX, 10 minutes, shown
// once, with a count-down and a copy button), see the code history (no code in it) and cancel the open code after a
// confirmation. Creating a code cancels the previous open one; a tablet that pairs revokes the machine's key in use and
// receives a new one, so the key list is reloaded when the open code turns USED. No delete anywhere.
import { useEffect, useRef, useState } from 'react'
import { Copy, Link2, XCircle } from 'lucide-react'
import { toast } from 'sonner'
import { ApiError, serverNow } from '../../api/client.ts'
import { kioskPairingApi, usersApi } from '../../api/resources.ts'
import type { KioskCredential, Machine, PairingCode, PairingCodeCreated } from '../../api/resources.ts'
import { AlertDialog, AlertDialogCancel, AlertDialogContent, AlertDialogDescription, AlertDialogFooter, AlertDialogTitle } from '../../components/ui/alert-dialog.tsx'
import { Button } from '../../components/ui/button.tsx'
import { StatusBadge } from '../../components/ui/status-badge.tsx'
import { cn } from '../../lib/cn.ts'
import { formatDateTime } from '../../lib/format.ts'
import { ConfirmDialog, DataTable, useDialog } from '../kit.tsx'
import type { Column } from '../kit.tsx'
import { useApi, errorMessage } from '../useApi.ts'
import { useSession } from '../useSession.ts'
import { useReturnFocus } from '../return-focus.ts'
import { maskedKey } from '../machine-detail.ts'
import {
  PAIRING_NO_CODE, countdown, describePairingError, formatPairingCode, openPairingCode, personLabel, remainingMs, remainingText, spellPairingCode,
} from '../kiosk-pairing.ts'

/** While a code can still be typed, the history is read again this often so “Đã ghép” shows up without a click. */
const OPEN_POLL_MS = 5_000
const NO_NAMES: Readonly<Record<string, string>> = {}

type PairingTarget = { kind: 'create' } | { kind: 'cancel'; code: PairingCode; id: string }

/** `activeKey`: the key in use (when the person can list keys), named in the warning; `onPaired` reloads the key list. */
export function PairingPanel({ machine, activeKey, onPaired }: { machine: Machine; activeKey?: KioskCredential; onPaired: () => void }) {
  const { session, can } = useSession()
  // Polls only while the server reports an OPEN code (it reports EXPIRED once the 10 minutes are up, so polling stops).
  const [hasOpen, setHasOpen] = useState(false)
  const state = useApi(signal => kioskPairingApi.list(machine.id, signal).then(codes => {
    setHasOpen(!!openPairingCode(codes))
    return codes
  }), `${machine.id}|pairing-codes`, { pollMs: hasOpen ? OPEN_POLL_MS : undefined })
  const canUsers = can('USER_READ')
  const names = useApi(signal => canUsers ? usersApi.list({ page: 0, size: 100 }, signal)
    .then(page => Object.fromEntries(page.content.filter(user => user.id).map(user => [user.id as string, user.fullName || user.email || '']))) : Promise.resolve(NO_NAMES), `pairing-users|${canUsers}`).data ?? NO_NAMES
  const dialog = useDialog<PairingTarget>()
  const target = dialog.value
  const forbidden = state.error instanceof ApiError && state.error.status === 403
  const open = openPairingCode(state.data)
  const selfId = session?.user.id

  // An OPEN code that turns USED means a tablet paired: the key in use changed.
  const lastOpen = useRef<string | null>(null)
  useEffect(() => {
    const previous = lastOpen.current
    if (previous && state.data?.some(code => code.id === previous && code.status === 'USED')) onPaired()
    lastOpen.current = open?.id ?? null
  }, [state.data, open?.id, onPaired])

  const columns: Column<PairingCode>[] = [
    { head: 'Trạng thái', cell: code => <span className="grid gap-0.5">
      <StatusBadge domain="kioskPairingCode" value={code.status} />
      {code.status === 'CANCELLED' && <span className="text-[12px] text-muted-foreground">{code.cancelledBy ? `${personLabel(code.cancelledBy, names, selfId)} hủy` : 'Hệ thống đóng'} lúc {formatDateTime(code.cancelledAt)}</span>}
    </span> },
    { head: 'Người tạo', cell: code => personLabel(code.createdBy, names, selfId) },
    { head: 'Tạo lúc', nowrap: true, cell: code => formatDateTime(code.createdAt) },
    { head: 'Hết hạn lúc', nowrap: true, cell: code => formatDateTime(code.expiresAt) },
    { head: 'Dùng lúc', nowrap: true, cell: code => code.usedAt ? formatDateTime(code.usedAt) : <span className="text-muted-foreground">Chưa dùng</span> },
    { head: 'Thao tác', cell: code => {
      const id = code.id
      if (code.status !== 'OPEN' || !id) return <span className="text-[13px] text-muted-foreground">Không còn dùng được</span>
      return <Button type="button" size="sm" variant="outline" className="text-destructive" data-focus-key={`pairing-cancel-${id}`}
        aria-label={`Hủy mã ghép tạo lúc ${formatDateTime(code.createdAt)}`} onClick={() => dialog.open({ kind: 'cancel', code, id })}><XCircle aria-hidden="true" />Hủy mã</Button>
    } },
  ]

  return <section aria-labelledby="pairing-title" className="mb-8">
    <div className="mb-4 flex flex-wrap items-end justify-between gap-3">
      <div>
        <h2 id="pairing-title" className="text-base font-semibold">Ghép kiosk bằng mã</h2>
        <p className="mt-1! max-w-[70ch] text-[13px] text-muted-foreground">Cách nên dùng để cài hoặc đổi tablet: tạo mã ghép rồi nhập mã ở màn hình cài đặt của kiosk trong 10 phút. Mã dùng một lần; khi ghép xong, khóa đang dùng của máy bị thu hồi và tablet tự nhận khóa mới, không cần chép khóa.</p>
        {machine.status === 'INACTIVE' && <p className="mt-1.5! text-[13px] font-medium">Máy đang Ngừng hoạt động: chuyển máy sang Hoạt động hoặc Bảo trì trước khi tạo mã ghép.</p>}
      </div>
      {!forbidden && state.data && <Button type="button" data-focus-key="pairing-create" onClick={() => dialog.open({ kind: 'create' })}>
        <Link2 aria-hidden="true" />Tạo mã ghép</Button>}
    </div>
    <DataTable state={state} rows={state.data} rowKey={code => code.id ?? `${code.createdAt}`} columns={columns} caption="Lịch sử mã ghép kiosk"
      empty="Máy chưa có mã ghép nào. Bấm “Tạo mã ghép” khi cần cài hoặc đổi tablet cho kiosk." />
    {target?.kind === 'create' && <CreatePairingDialog machine={machine} open={open} activeKey={activeKey} codes={state.data} close={dialog.close} done={state.reload} />}
    {target?.kind === 'cancel' && <ConfirmDialog title={`Hủy mã ghép tạo lúc ${formatDateTime(target.code.createdAt)}?`} confirmLabel="Hủy mã" danger close={dialog.close}
      successMessage="Đã hủy mã ghép" successDescription={`Máy ${machine.code}: mã này không dùng để ghép được nữa.`}
      message={<>Kiosk nhập mã này sẽ bị từ chối. Khóa đang dùng của máy <strong className="font-medium text-foreground">{machine.code}</strong> không thay đổi. Mã đã hủy được giữ trong lịch sử, không bật lại được; cần ghép thì tạo mã mới.</>}
      onConfirm={async () => {
        try { await kioskPairingApi.cancel(machine.id, target.id) } catch (error) {
          if (error instanceof ApiError && (error.status === 404 || error.status === 409)) state.reload()
          throw describePairingError(error, 'cancel')
        }
        state.reload()
      }} />}
  </section>
}

/**
 * Create a code: confirm (says which open code is cancelled and which key a pairing will revoke), then show the code
 * once, large, with its expiry in Vietnam time and a count-down. The code lives only in this component's state; Esc and
 * clicks outside cannot close it while it is shown. When the history shows it USED, the dialog says the tablet paired.
 */
function CreatePairingDialog({ machine, open, activeKey, codes, close, done }: {
  machine: Machine; open?: PairingCode; activeKey?: KioskCredential; codes?: PairingCode[]; close: () => void; done: () => void
}) {
  const [created, setCreated] = useState<PairingCodeCreated | null>(null)
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState('')
  const [copied, setCopied] = useState<'' | 'ok' | 'fail'>('')
  const [now, setNow] = useState(() => serverNow())
  const copyRef = useRef<HTMLButtonElement>(null)
  const codeRef = useRef<HTMLInputElement>(null)
  const { onCloseAutoFocus } = useReturnFocus()
  const code = created?.code ? formatPairingCode(created.code) : ''
  const shown = !!code
  const left = remainingMs(created?.expiresAt, now)
  const used = created?.id ? codes?.find(row => row.id === created.id && row.status === 'USED') : undefined
  const expired = shown && !used && left <= 0

  useEffect(() => { if (shown) copyRef.current?.focus() }, [shown])
  useEffect(() => {
    if (!shown || used || expired) return
    const timer = window.setInterval(() => setNow(serverNow()), 1000)
    return () => window.clearInterval(timer)
  }, [shown, used, expired])
  // Announced at most once a minute (the visible count-down is not live).
  const spoken = shown ? (used ? '' : remainingText(left)) : ''

  async function create() {
    if (pending) return
    setPending(true); setFailure(''); setCopied('')
    try {
      const result = await kioskPairingApi.create(machine.id)
      if (!result?.code) setFailure(PAIRING_NO_CODE)
      setCreated(result?.code ? result : null)
      setNow(serverNow())
      done()
    } catch (error) {
      if (error instanceof ApiError && (error.status === 404 || error.status === 409)) done()
      setFailure(errorMessage(describePairingError(error, 'create')))
    } finally { setPending(false) }
  }
  async function copy() {
    try { await navigator.clipboard.writeText(code); setCopied('ok') } catch {
      codeRef.current?.focus()
      codeRef.current?.select()
      setCopied('fail')
    }
  }
  function finish() {
    setCreated(null)
    close()
    if (used) toast.success('Đã ghép kiosk', { description: `Máy ${machine.code}` })
  }

  return <AlertDialog open onOpenChange={next => { if (!next && !pending && !shown) close() }}>
    <AlertDialogContent aria-busy={pending} className="max-w-lg" onCloseAutoFocus={onCloseAutoFocus}
      onEscapeKeyDown={event => { if (pending || shown) event.preventDefault() }}>
      {!shown ? <>
        <AlertDialogTitle>Tạo mã ghép kiosk cho máy {machine.code}?</AlertDialogTitle>
        <AlertDialogDescription asChild><div className="grid gap-2">
          <p>Mã gồm 8 ký tự, dùng một lần và hết hạn sau 10 phút. Mã chỉ hiện một lần ngay sau khi tạo: chuẩn bị sẵn tablet ở màn hình cài đặt kiosk.</p>
          {open && <p className="rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3 py-2 text-status-warning-foreground">
            Mã đang chờ ghép (hết hạn lúc {formatDateTime(open.expiresAt)}) sẽ bị hủy; tablet nhập mã cũ sẽ bị từ chối.</p>}
          {activeKey && <p>Khi tablet ghép xong, khóa đang dùng <span className="font-mono">{maskedKey(activeKey.keyPrefix)}</span> bị thu hồi ngay; thiết bị đang dùng khóa đó ngừng hoạt động.</p>}
        </div></AlertDialogDescription>
        {failure && <p className="my-1! rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-destructive" role="alert">{failure}</p>}
        <AlertDialogFooter>
          <AlertDialogCancel disabled={pending}>Hủy</AlertDialogCancel>
          <Button type="button" disabled={pending} onClick={create}>{pending ? 'Đang tạo…' : open ? 'Tạo mã mới và hủy mã cũ' : 'Tạo mã ghép'}</Button>
        </AlertDialogFooter>
      </> : <>
        <AlertDialogTitle>Mã ghép kiosk của máy {machine.code}</AlertDialogTitle>
        <AlertDialogDescription asChild><div className="grid gap-2">
          {used
            ? <p className="rounded-lg border border-status-success-foreground/30 bg-status-success px-3 py-2 font-medium text-status-success-foreground" role="status">
              Kiosk đã ghép xong lúc {formatDateTime(used.usedAt)}. Khóa cũ của máy đã bị thu hồi; danh sách khóa đã được tải lại.</p>
            : <p className="rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3 py-2 font-medium text-status-warning-foreground">
              Mã chỉ hiện lần này; sau khi đóng, không ai xem lại được. Quên mã thì tạo mã mới (mã này sẽ bị hủy).</p>}
          <p>Nhập mã ở màn hình cài đặt của kiosk. Không phân biệt hoa thường; chữ O được hiểu là số 0, chữ I và L là số 1.</p>
        </div></AlertDialogDescription>
        <div className={cn('grid justify-items-center gap-2 rounded-lg border border-dashed border-primary bg-primary/5 px-3 py-4', (expired || used) && 'opacity-60')}>
          <span className="sr-only">Mã ghép: {spellPairingCode(code)}</span>
          <input ref={codeRef} value={code} readOnly aria-label="Mã ghép" spellCheck={false} onFocus={event => event.currentTarget.select()}
            className="w-full bg-transparent text-center font-mono text-4xl font-semibold tracking-[0.18em] text-foreground outline-none focus-visible:rounded-md focus-visible:ring-3 focus-visible:ring-ring/40 max-[420px]:text-3xl" />
          <p className="text-center text-[13px]">
            Hết hạn lúc <span className="font-medium">{formatDateTime(created?.expiresAt)}</span>
            {!used && <> · {expired ? <span className="font-medium text-destructive">đã hết hạn</span> : <>còn <span className="font-mono tabular-nums font-medium">{countdown(left)}</span></>}</>}
          </p>
          <span role="status" className="sr-only">{spoken}</span>
        </div>
        {expired && <p className="rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-destructive" role="alert">Mã đã hết hạn và không dùng được nữa. Bấm “Tạo mã mới” nếu vẫn cần ghép.</p>}
        {failure && <p className="rounded-lg border border-destructive/30 bg-destructive/8 px-3.5 py-2.5 text-destructive" role="alert">{failure}</p>}
        <div className="flex flex-wrap items-center gap-3">
          {!expired && !used && <Button ref={copyRef} type="button" onClick={copy}><Copy aria-hidden="true" />Sao chép mã</Button>}
          {expired && <Button type="button" disabled={pending} onClick={create}>{pending ? 'Đang tạo…' : 'Tạo mã mới'}</Button>}
          <span role="status" className="text-[13px] text-muted-foreground">
            {copied === 'ok' ? 'Đã sao chép vào bộ nhớ tạm.' : copied === 'fail' ? 'Không tự sao chép được; mã đã được bôi đen, nhấn Ctrl+C để sao chép.' : ''}</span>
        </div>
        <AlertDialogFooter>
          <Button type="button" variant="outline" onClick={finish}>{used ? 'Đóng' : 'Đóng (mã vẫn dùng được tới khi hết hạn)'}</Button>
        </AlertDialogFooter>
      </>}
    </AlertDialogContent>
  </AlertDialog>
}
