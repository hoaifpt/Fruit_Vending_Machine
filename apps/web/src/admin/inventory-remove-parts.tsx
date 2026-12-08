// Taking boxes out of a slot by hand (POST /inventory/{id}/remove, INVENTORY_REMOVE_EXECUTE), shared by I2 Tồn kho (one
// box) and "Việc của tôi" of STAFF (every expired box of a slot at once). #89: only the STAFF assignee of an IN_PROGRESS
// work order of the machine, and the removal is recorded under it. #93: under a work order with tasks the box must be in
// an OPEN task of its column; the reason is the task's and the Staff's text goes in the note (required for a damaged
// box). A work order started before tasks existed keeps the free reason. Rules: ./inventory-load.ts, ./work-order-tasks.ts.
import { useId, useState } from 'react'
import { inventoryApi } from '../api/resources.ts'
import type { InventoryItem, WorkOrderTask } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { NativeSelect, Textarea } from '../components/ui/input.tsx'
import { formatDateTime } from '../lib/format.ts'
import { QUICK_REASONS, REASON_MAX, describeRemoveFailure, reasonProblem, removeBody } from './inventory-load.ts'
import { boxStatusText } from './inventory-map.ts'
import { FormSheet, useForm } from './kit.tsx'
import { useMachineWork } from './machine-work.ts'
import type { MachineWork } from './machine-work.ts'
import { MyWorkLink, WorkOrderBar } from './machine-work-parts.tsx'
import { NO_WORK_ORDER } from './maintenance-commands.ts'
import { EXPIRED_REASON, clearExpiredFailure, removeBoxes } from './my-work.ts'
import { REMOVE_NOTE_MAX, isLegacy, manualRemoveBody, removalTasks, taskTypeLabel } from './work-order-tasks.ts'

/** Box to take out, with where it sits (for the Sheet text). */
export interface RemoveTarget { item: InventoryItem; slotCode?: string; head?: boolean }

const WARN_BOX = 'mb-3 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground'

/** One-tap reasons, then the field. Legacy work order: the reason (1–500, required); under a task: the note (≤ 450). */
function ReasonField({ reason, setReason, error, asNote, required }: { reason: string; setReason: (value: string) => void; error?: string; asNote?: boolean; required?: boolean }) {
  const quickId = useId()
  const max = asNote ? REMOVE_NOTE_MAX : REASON_MAX
  return <>
    <p id={quickId} className="mb-1.5 text-[13px] font-medium">{asNote ? 'Ghi chú thường gặp' : 'Lý do thường gặp'}</p>
    <div role="group" aria-labelledby={quickId} className="mb-3 flex flex-wrap gap-2">
      {QUICK_REASONS.map(text => <Button key={text} type="button" variant="outline" size="sm" className="max-sm:h-11" aria-pressed={reason.trim() === text}
        onClick={() => setReason(text)}>{text}</Button>)}
    </div>
    <FormField label={asNote ? 'Ghi chú' : 'Lý do rút hộp'} required={asNote ? required : true} error={error}
      hint={`${asNote ? 'Lý do được ghi theo việc của phiếu; ghi thêm điều bạn thấy.' : 'Chọn lý do ở trên hoặc tự nhập.'} ${reason.trim().length}/${max} ký tự.`} className="mb-2">
      <Textarea value={reason} maxLength={max} className="max-sm:text-base" onChange={event => setReason(event.target.value)} />
    </FormField>
  </>
}

/** Work order line, task choice and the "no work order" notice of a removal Sheet. */
function RemoveScope({ work, tasks, taskId, setTaskId, slotCode }: {
  work: MachineWork; tasks: readonly WorkOrderTask[]; taskId: string; setTaskId: (value: string) => void; slotCode: string
}) {
  if (work.loading || work.error) return <WorkOrderBar work={work} className="mb-3" />
  if (work.hasWorkOrder === false) return <p role="alert" className={WARN_BOX}>{NO_WORK_ORDER.reason} {NO_WORK_ORDER.next} <MyWorkLink /></p>
  const selected = work.selected
  if (!selected) return null
  return <>
    <WorkOrderBar work={work} className="mb-3" />
    {!isLegacy(selected) && (work.tasksError && !work.tasks
      ? <p role="alert" className={WARN_BOX}>Không tải được việc của phiếu. Đóng rồi mở lại để thử lại.</p>
      : !work.tasks ? <p role="status" className="mb-3 text-[13px] text-muted-foreground">Đang tải việc của phiếu…</p>
      : !tasks.length ? <p role="alert" className={WARN_BOX}>Phiếu không có việc đang mở nào cho phép rút hộp này ở ngăn {slotCode}. Nhờ Quản trị viên thêm việc vào phiếu (ví dụ rút hộp hỏng) nếu cần.</p>
      : tasks.length > 1 ? <FormField label="Theo việc" className="mb-3">
        <NativeSelect value={taskId || tasks[0].id} onChange={event => setTaskId(event.target.value)}>
          {tasks.map(task => <option key={task.id} value={task.id}>{taskTypeLabel(task.type)}</option>)}
        </NativeSelect>
      </FormField>
      : <p className="mb-3 text-[13px]">Theo việc: <strong className="font-medium">{taskTypeLabel(tasks[0].type)}</strong>.</p>)}
  </>
}

/**
 * Take one box out (only after it is physically out of the machine), under the caller's work order of the machine.
 * 409/404: the box changed, the caller reloads (`stale`) and the Sheet says so.
 */
export function RemoveSheet({ target, close, done, stale }: { target: RemoveTarget; close: () => void; done: () => void; stale: () => void }) {
  const { item } = target
  const form = useForm({ reason: '' })
  const reason = form.values.reason
  const slotCode = target.slotCode ?? item.slotCode ?? '—'
  const status = boxStatusText(item)
  const work = useMachineWork(item.machineId, true)
  const tasks = work.selected && !isLegacy(work.selected) ? removalTasks(work.tasks, item.slotId, item) : []
  const [taskId, setTaskId] = useState('')
  const task = tasks.find(candidate => candidate.id === taskId) ?? tasks[0]
  const legacy = isLegacy(work.selected)
  return <FormSheet title="Rút hộp khỏi ngăn" submitLabel="Rút hộp" danger close={close} onFieldErrors={form.setErrors}
    successMessage="Đã rút hộp" successDescription={`Ngăn ${slotCode} · ${item.productName ?? ''}`.trim()}
    description="Chỉ xác nhận sau khi đã lấy hộp ra khỏi máy. Hộp chuyển sang Đã rút, được ghi vào lịch sử và vào phiếu bạn đang làm."
    onSubmit={async () => {
      if (!work.selected) throw new Error(work.hasWorkOrder === false ? `${NO_WORK_ORDER.reason} ${NO_WORK_ORDER.next}` : 'Chưa tải xong phiếu bạn đang làm. Thử lại sau giây lát.')
      let body
      if (legacy) {
        const problem = reasonProblem(reason)
        if (problem) form.fail({ reason: problem })
        body = removeBody(reason, work.selected.id!)
      } else {
        const built = manualRemoveBody(work.selected, task, reason)
        if (!built.body) form.fail({ reason: built.error ?? '' })
        body = built.body!
      }
      try { await inventoryApi.remove(item.id ?? '', body) } catch (error) {
        const described = describeRemoveFailure(error)
        if (described.stale) { stale(); work.reload() }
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
    <RemoveScope work={work} tasks={tasks} taskId={taskId} setTaskId={setTaskId} slotCode={slotCode} />
    <ReasonField reason={reason} setReason={form.set('reason')} error={form.errors.reason} asNote={!legacy} required={task?.type === 'REMOVE_DAMAGED'} />
  </FormSheet>
}

/**
 * "Dọn ngăn hết hạn": every expired box of one slot recorded as taken out, one request per box in dispense order (head
 * first), under the caller's work order (task REMOVE_EXPIRED, or EMPTY_COLUMN, of the slot). Confirmed only once the boxes
 * are physically out. A refusal stops the run: the boxes already recorded stay recorded, the slot is reloaded and the
 * Sheet says how many went through.
 */
export function ClearExpiredSheet({ slotCode, machineLabel, items, close, done, stale }: {
  slotCode: string; machineLabel: string; items: InventoryItem[]; close: () => void; done: () => void; stale: () => void
}) {
  const form = useForm({ reason: EXPIRED_REASON })
  const reason = form.values.reason
  const total = items.length
  const first = items[0]
  const work = useMachineWork(first?.machineId, true)
  const legacy = isLegacy(work.selected)
  const tasks = work.selected && !legacy && first ? removalTasks(work.tasks, first.slotId, first) : []
  const [taskId, setTaskId] = useState('')
  const task = tasks.find(candidate => candidate.id === taskId) ?? tasks[0]
  return <FormSheet title={`Dọn ngăn ${slotCode} hết hạn`} submitLabel={`Đã lấy ra ${total} hộp`} danger close={close} onFieldErrors={form.setErrors}
    successMessage={`Đã dọn ${total} hộp hết hạn`} successDescription={`${machineLabel} · Ngăn ${slotCode}`}
    description={`Lấy hết ${total} hộp hết hạn dưới đây ra khỏi ngăn ${slotCode}, rồi mới xác nhận. Mỗi hộp chuyển sang Đã rút, được ghi vào lịch sử và vào phiếu bạn đang làm.`}
    onSubmit={async () => {
      if (!work.selected) throw new Error(work.hasWorkOrder === false ? `${NO_WORK_ORDER.reason} ${NO_WORK_ORDER.next}` : 'Chưa tải xong phiếu bạn đang làm. Thử lại sau giây lát.')
      let body
      if (legacy) {
        const problem = reasonProblem(reason)
        if (problem) form.fail({ reason: problem })
        body = removeBody(reason, work.selected.id!)
      } else {
        const built = manualRemoveBody(work.selected, task, reason)
        if (!built.body) form.fail({ reason: built.error ?? '' })
        body = built.body!
      }
      const result = await removeBoxes(items, item => inventoryApi.remove(item.id ?? '', body))
      if (result.failed) {
        const described = describeRemoveFailure(result.failed.error)
        stale(); work.reload()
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
    <RemoveScope work={work} tasks={tasks} taskId={taskId} setTaskId={setTaskId} slotCode={slotCode} />
    <ReasonField reason={reason} setReason={form.set('reason')} error={form.errors.reason} asNote={!legacy} required={task?.type === 'REMOVE_DAMAGED'} />
  </FormSheet>
}
