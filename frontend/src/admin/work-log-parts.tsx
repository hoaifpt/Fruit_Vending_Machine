// "Hồ sơ làm việc" of a work order (V33, ĐX-3): what the assignee did, kept for the admin to check later instead of a
// review step. GET /work-orders/{id}/work-log: who, when accepted / checked in / checked out, how long, the check-in and
// check-out photos, the column commands, bowls per column, notes and the alerts closed. Read only.
import type { WorkLog, WorkOrder } from '../api/resources.ts'
import { formatDateTime } from '../lib/format.ts'
import { ErrorState, Loading } from './kit.tsx'
import { HEADING, HINT, PANEL } from './payment-parts.tsx'
import { useApi } from './useApi.ts'
import { URL_REFRESH_MS } from './work-order-evidence-hooks.ts'
import { PhotoGrid } from './work-order-evidence-parts.tsx'
import { alertTypeLabel } from './alerts.ts'
import { commandLabel, commandStatusLabel } from './maintenance-commands.ts'
import { durationText, hasWorkLog, workLogPhotos } from './work-log.ts'
import { workOrdersApi } from '../api/resources.ts'

export function WorkLogPanel({ ticket }: { ticket: WorkOrder }) {
  const active = hasWorkLog(ticket)
  const state = useApi(signal => (active ? workOrdersApi.workLog(ticket.id!, signal) : Promise.resolve(undefined)),
    `${ticket.id}|work-log|${active}|${ticket.version ?? ''}`, { pollMs: active ? URL_REFRESH_MS : undefined })
  if (!active) return null
  return <section className={PANEL} aria-labelledby="ticket-work-log">
    <h2 id="ticket-work-log" className={HEADING}>Hồ sơ làm việc</h2>
    {state.error && !state.data ? <ErrorState error={state.error} retry={state.reload} />
      : !state.data ? <Loading label="Đang tải hồ sơ làm việc…" rows={3} />
      : <WorkLogBody log={state.data} refresh={state.reload} />}
  </section>
}

function WorkLogBody({ log, refresh }: { log: WorkLog; refresh: () => void }) {
  const photos = workLogPhotos(log)
  return <div className="grid gap-5 text-[14px]">
    <dl className="grid grid-cols-[minmax(0,auto)_minmax(0,1fr)] gap-x-4 gap-y-2 [&_dt]:text-muted-foreground">
      <dt>Người làm</dt><dd>{log.assignee?.fullName || '—'}</dd>
      <dt>Nhận việc</dt><dd>{log.acceptedAt ? formatDateTime(log.acceptedAt) : '—'}</dd>
      <dt>Check-in</dt><dd>{log.checkedInAt ? formatDateTime(log.checkedInAt) : 'Chưa check-in'}</dd>
      <dt>Check-out</dt><dd>{log.checkedOutAt ? formatDateTime(log.checkedOutAt) : 'Chưa check-out'}</dd>
      <dt>Thời gian tại máy</dt><dd>{durationText(log.durationMinutes, !log.checkedOutAt)}</dd>
    </dl>
    <div className="grid gap-2">
      <h3 className="text-[14px] font-semibold">Ảnh check-in</h3>
      <PhotoGrid photos={photos.checkIn} title="Ảnh check-in" empty="Chưa có ảnh check-in." refresh={refresh} />
    </div>
    <div className="grid gap-2">
      <h3 className="text-[14px] font-semibold">Ảnh check-out</h3>
      <PhotoGrid photos={photos.checkOut} title="Ảnh check-out" empty={log.checkedOutAt ? 'Không có ảnh.' : 'Có sau khi check-out.'} refresh={refresh} />
    </div>
    {log.slots.length > 0 && <div className="grid gap-2">
      <h3 className="text-[14px] font-semibold">Theo ngăn</h3>
      <div className="overflow-x-auto"><table className="w-full text-left text-[13px]">
        <thead className="text-muted-foreground"><tr><th className="py-1 pr-3 font-medium">Ngăn</th><th className="py-1 pr-3 font-medium">Nạp</th><th className="py-1 pr-3 font-medium">Rút</th><th className="py-1 pr-3 font-medium">Giao khách</th><th className="py-1 font-medium">Cảm biến đếm</th></tr></thead>
        <tbody>{log.slots.map(slot => <tr key={slot.columnCode} className="border-t">
          <td className="py-1.5 pr-3 font-mono">{slot.columnCode}</td><td className="py-1.5 pr-3">{slot.loaded}</td><td className="py-1.5 pr-3">{slot.removed}</td>
          <td className="py-1.5 pr-3">{slot.handedToCustomer}</td><td className="py-1.5">{slot.sensorCount ?? '—'}</td>
        </tr>)}</tbody>
      </table></div>
    </div>}
    {log.commands.length > 0 && <div className="grid gap-2">
      <h3 className="text-[14px] font-semibold">Lệnh đã gửi xuống máy</h3>
      <ul className="grid gap-1 text-[13px]">{log.commands.map((command, index) => <li key={`${command.at}-${index}`}>
        {formatDateTime(command.at)} · {commandLabel(command.operation)}{command.columnCode ? ` · ngăn ${command.columnCode}` : ''} · {commandStatusLabel(command.status)}{typeof command.bowlCount === 'number' ? ` · cảm biến đếm ${command.bowlCount} hộp` : ''}
      </li>)}</ul>
    </div>}
    {log.notes.length > 0 && <div className="grid gap-2">
      <h3 className="text-[14px] font-semibold">Ghi chú</h3>
      <ul className="grid gap-1.5 text-[13px]">{log.notes.map((note, index) => <li key={`${note.at}-${index}`} className="whitespace-pre-wrap break-words">
        <span className="text-muted-foreground">{formatDateTime(note.at)} · {note.author?.fullName || 'Không rõ người ghi'}: </span>{note.note}
      </li>)}</ul>
    </div>}
    {log.resolvedAlerts.length > 0 && <p className={HINT}>Đã đóng {log.resolvedAlerts.length} cảnh báo: {log.resolvedAlerts.map(alert => alertTypeLabel(alert.type ?? undefined)).filter(Boolean).join('; ')}.</p>}
  </div>
}
