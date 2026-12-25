// "Làm theo phiếu": which of the caller's IN_PROGRESS work orders of the machine the column work is recorded under
// (#89), with a one-line view of its tasks (#93). Logic: ./machine-work.ts, ./work-order-tasks.ts.
import { useId } from 'react'
import { Button } from '../components/ui/button.tsx'
import { NativeSelect } from '../components/ui/input.tsx'
import { Link, OpenButton } from './kit.tsx'
import type { MachineWork } from './machine-work.ts'
import { MY_WORK_PATH } from './my-work.ts'
import { ticketPath } from './tickets.ts'
import { errorMessage } from './useApi.ts'
import { isLegacy, taskSummaryText } from './work-order-tasks.ts'

const LINK = 'font-medium text-primary underline-offset-4 hover:underline'

/** Shown above column commands and in the remove Sheets. Says nothing while there is no work order (the lock says it). */
export function WorkOrderBar({ work, className }: { work: MachineWork; className?: string }) {
  const selectId = useId()
  if (work.loading) return <p role="status" className={`text-[13px] text-muted-foreground ${className ?? ''}`}>Đang tìm phiếu bạn đang thực hiện cho máy này…</p>
  if (work.error) return <p role="alert" className={`flex flex-wrap items-center gap-2 text-[13px] text-destructive ${className ?? ''}`}>
    Không tải được phiếu bạn đang làm: {errorMessage(work.error)}<Button type="button" size="sm" variant="outline" onClick={work.reload}>Thử lại</Button></p>
  const orders = work.orders ?? []
  const selected = work.selected
  if (!orders.length || !selected) return null
  const summary = taskSummaryText(selected.taskSummary)
  return <div className={`grid gap-1 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px] ${className ?? ''}`}>
    {orders.length > 1
      ? <label htmlFor={selectId} className="grid max-w-md gap-1">
        <span className="font-medium">Làm theo phiếu</span>
        <NativeSelect id={selectId} value={selected.id} onChange={event => work.select(event.target.value)}>
          {orders.map(order => <option key={order.id} value={order.id}>{order.code} · {order.title}</option>)}
        </NativeSelect>
      </label>
      : <p><span className="text-muted-foreground">Làm theo phiếu </span>
        <Link to={ticketPath(selected.id)} className={`${LINK} font-mono`}>{selected.code}</Link> · {selected.title}</p>}
    <p className="text-muted-foreground">
      {isLegacy(selected)
        ? 'Phiếu lập trước khi có danh sách việc theo cột: bạn tự chọn lý do khi rút hộp.'
        : summary ? `Việc theo cột: ${summary}. Chỉ thao tác thuộc việc đang mở của ngăn mới gửi được; lý do lấy theo việc.` : 'Phiếu chưa có việc theo cột nào: chỉ đóng cổng nạp / đóng cột được. Cần rút hộp thì thêm việc vào phiếu (quyền Quản trị viên).'}
      {orders.length > 1 ? <> <Link to={ticketPath(selected.id)} className={LINK}>Mở phiếu</Link></> : null}
    </p>
  </div>
}

/** Button to "Việc của tôi" for the NO_WORK_ORDER lock. */
export function MyWorkLink() {
  return <OpenButton to={MY_WORK_PATH} className="mt-2 flex">Mở Việc của tôi</OpenButton>
}
