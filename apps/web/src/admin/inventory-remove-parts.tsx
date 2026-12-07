// Taking boxes out of a slot by hand (POST /inventory/{id}/remove, INVENTORY_WRITE), shared by I2 Tồn kho (one box) and
// "Việc của tôi" of STAFF (every expired box of a slot at once). Rules: ./inventory-load.ts (reason), ./my-work.ts (batch).
import { useId } from 'react'
import { inventoryApi } from '../api/resources.ts'
import type { InventoryItem } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Textarea } from '../components/ui/input.tsx'
import { formatDateTime } from '../lib/format.ts'
import { QUICK_REASONS, REASON_MAX, describeRemoveFailure, reasonProblem, removeBody } from './inventory-load.ts'
import { boxStatusText } from './inventory-map.ts'
import { FormSheet, useForm } from './kit.tsx'
import { EXPIRED_REASON, clearExpiredFailure, removeBoxes } from './my-work.ts'

/** Box to take out, with where it sits (for the Sheet text). */
export interface RemoveTarget { item: InventoryItem; slotCode?: string; head?: boolean }

/** One-tap reasons, then the field (1–500 characters). */
function ReasonField({ reason, setReason, error }: { reason: string; setReason: (value: string) => void; error?: string }) {
  const quickId = useId()
  return <>
    <p id={quickId} className="mb-1.5 text-[13px] font-medium">Lý do thường gặp</p>
    <div role="group" aria-labelledby={quickId} className="mb-3 flex flex-wrap gap-2">
      {QUICK_REASONS.map(text => <Button key={text} type="button" variant="outline" size="sm" className="max-sm:h-11" aria-pressed={reason.trim() === text}
        onClick={() => setReason(text)}>{text}</Button>)}
    </div>
    <FormField label="Lý do rút hộp" required error={error} hint={`Chọn lý do ở trên hoặc tự nhập. ${reason.trim().length}/${REASON_MAX} ký tự.`} className="mb-2">
      <Textarea value={reason} maxLength={REASON_MAX} className="max-sm:text-base" onChange={event => setReason(event.target.value)} />
    </FormField>
  </>
}

/**
 * Take one box out (only after it is physically out of the machine). The reason is required (1–500 characters, sent
 * trimmed as { reason }); common reasons fill it in one tap and can still be edited. 409/404: the box changed, the
 * caller reloads (`stale`) and the Sheet says so.
 */
export function RemoveSheet({ target, close, done, stale }: { target: RemoveTarget; close: () => void; done: () => void; stale: () => void }) {
  const { item } = target
  const form = useForm({ reason: '' })
  const reason = form.values.reason
  const slotCode = target.slotCode ?? item.slotCode ?? '—'
  const status = boxStatusText(item)
  return <FormSheet title="Rút hộp khỏi ngăn" submitLabel="Rút hộp" danger close={close} onFieldErrors={form.setErrors}
    successMessage="Đã rút hộp" successDescription={`Ngăn ${slotCode} · ${item.productName ?? ''}`.trim()}
    description="Chỉ xác nhận sau khi đã lấy hộp ra khỏi máy. Hộp chuyển sang Đã rút và lý do được ghi vào lịch sử."
    onSubmit={async () => {
      const problem = reasonProblem(reason)
      if (problem) form.fail({ reason: problem })
      try { await inventoryApi.remove(item.id ?? '', removeBody(reason).reason) } catch (error) {
        const described = describeRemoveFailure(error)
        if (described.stale) stale()
        throw described.error
      }
      done()
    }}>
    <dl className="mb-4 grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">
      <dt className="text-muted-foreground">Ngăn</dt><dd><span className="font-mono font-medium">{slotCode}</span>{target.head ? ' · hộp đáy' : ''}</dd>
      <dt className="text-muted-foreground">Sản phẩm</dt><dd>{item.productName}</dd>
      <dt className="text-muted-foreground">Lô</dt><dd className="font-mono break-all">{item.batchCode}</dd>
      <dt className="text-muted-foreground">Hạn dùng</dt><dd>{formatDateTime(item.expiresAt)}{status && <> · <span className="font-medium text-destructive">{status}</span></>}</dd>
    </dl>
    <ReasonField reason={reason} setReason={form.set('reason')} error={form.errors.reason} />
  </FormSheet>
}

/**
 * "Dọn ngăn hết hạn": every expired box of one slot recorded as taken out, one request per box in dispense order (head
 * first), all with the same reason (prefilled "Hộp hết hạn"). Confirmed only once the boxes are physically out. A refusal
 * stops the run: the boxes already recorded stay recorded, the slot is reloaded and the Sheet says how many went through.
 */
export function ClearExpiredSheet({ slotCode, machineLabel, items, close, done, stale }: {
  slotCode: string; machineLabel: string; items: InventoryItem[]; close: () => void; done: () => void; stale: () => void
}) {
  const form = useForm({ reason: EXPIRED_REASON })
  const reason = form.values.reason
  const total = items.length
  return <FormSheet title={`Dọn ngăn ${slotCode} hết hạn`} submitLabel={`Đã lấy ra ${total} hộp`} danger close={close} onFieldErrors={form.setErrors}
    successMessage={`Đã dọn ${total} hộp hết hạn`} successDescription={`${machineLabel} · Ngăn ${slotCode}`}
    description={`Lấy hết ${total} hộp hết hạn dưới đây ra khỏi ngăn ${slotCode}, rồi mới xác nhận. Mỗi hộp chuyển sang Đã rút, lý do được ghi vào lịch sử.`}
    onSubmit={async () => {
      const problem = reasonProblem(reason)
      if (problem) form.fail({ reason: problem })
      const text = removeBody(reason).reason
      const result = await removeBoxes(items, item => inventoryApi.remove(item.id ?? '', text))
      if (result.failed) {
        const described = describeRemoveFailure(result.failed.error)
        stale()
        throw new Error(clearExpiredFailure(result.done, total, described.error))
      }
      done()
    }}>
    <ol className="mb-4 grid gap-1.5 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]" aria-label={`Hộp hết hạn của ngăn ${slotCode}`}>
      {items.map((item, index) => <li key={item.id} className="grid gap-0.5">
        <span><span className="tabular-nums text-muted-foreground">#{index + 1}</span> {item.productName} · <span className="font-mono">{item.batchCode}</span></span>
        <span className="text-xs text-muted-foreground">HSD {formatDateTime(item.expiresAt)} · <span className="font-medium text-destructive">{boxStatusText(item) || 'Hết hạn'}</span></span>
      </li>)}
    </ol>
    <ReasonField reason={reason} setReason={form.set('reason')} error={form.errors.reason} />
  </FormSheet>
}
