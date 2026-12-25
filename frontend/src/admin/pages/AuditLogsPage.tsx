// A4 Nhật ký thao tác (backend audit log, GET /audit-logs), ADMIN only (AUDIT_LOG_READ), read only: who changed what and
// when, newest first, filters on the URL and applied by the server. A row opens a centred window with the state before and
// after as recorded (escaped text, never HTML). Rules and labels: ../audit-logs.ts.
import { useState } from 'react'
import { auditLogsApi } from '../../api/resources.ts'
import type { AuditLog } from '../../api/resources.ts'
import { Button } from '../../components/ui/button.tsx'
import { FilterBar } from '../../components/ui/filter-bar.tsx'
import { Sheet, SheetContent, SheetDescription, SheetTitle } from '../../components/ui/sheet.tsx'
import { formatDateTime } from '../../lib/format.ts'
import { useQueryParams } from '../../lib/router.ts'
import { activeFilterCount, clearFiltersPatch } from '../../lib/table-query.ts'
import {
  AUDIT_ACTION_LABELS, AUDIT_ENTITY_LABELS, AUDIT_FILTER_KEYS, auditActionLabel, auditActorText, auditChangedKeys, auditEntityLabel, auditEntityPath,
  auditListQuery, auditOptions, auditRangeProblem, auditValueText, readAuditFilters,
} from '../audit-logs.ts'
import { DataTable, DateFilter, Field, OpenButton, PAGE_SIZE, PageHead, Pagination, SearchFilter, SelectFilter } from '../kit.tsx'
import { SearchSelect } from '../options-parts.tsx'
import { useReturnFocus } from '../return-focus.ts'
import { useApi } from '../useApi.ts'
import { useSession } from '../useSession.ts'

const PRE = 'max-h-80 overflow-auto rounded-lg border bg-muted/40 p-3 font-mono text-xs whitespace-pre-wrap break-all'
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i

function AuditLogsPage() {
  const { params, update } = useQueryParams()
  const filters = readAuditFilters(params)
  const rangeProblem = auditRangeProblem(filters)
  const { can } = useSession()
  const canUsers = can('USER_READ')
  const state = useApi(signal => (rangeProblem ? Promise.resolve(undefined) : auditLogsApi.list(auditListQuery(filters, PAGE_SIZE), signal)), `${params.toString()}|${rangeProblem}`)
  const [open, setOpen] = useState<AuditLog | null>(null)
  return <>
    <PageHead title="Nhật ký thao tác" />
    <FilterBar activeCount={activeFilterCount(AUDIT_FILTER_KEYS.map(key => filters[key]))} onClear={() => update(clearFiltersPatch(AUDIT_FILTER_KEYS))}>
      <SelectFilter label="Hành động" value={filters.action} onChange={value => update({ action: value })} options={auditOptions(AUDIT_ACTION_LABELS, filters.action)} />
      <SelectFilter label="Loại đối tượng" value={filters.entityType} onChange={value => update({ entityType: value })} options={auditOptions(AUDIT_ENTITY_LABELS, filters.entityType)} />
      {canUsers && <Field label="Người thực hiện"><SearchSelect kind="users" label="Người thực hiện" value={filters.userId} empty="Tất cả" onChange={value => update({ userId: value })} /></Field>}
      <SearchFilter label="Mã đối tượng" value={filters.entityId} placeholder="Dán mã của bản ghi"
        onCommit={value => update({ entityId: UUID.test(value.trim()) ? value.trim() : '' })} />
      <DateFilter label="Từ ngày" value={filters.from} onChange={value => update({ from: value })} />
      <DateFilter label="Đến ngày" value={filters.to} onChange={value => update({ to: value })} />
    </FilterBar>
    {rangeProblem
      ? <p role="alert" className="mb-4 rounded-lg border border-status-warning-foreground/30 bg-status-warning px-3.5 py-2.5 text-[13px] text-status-warning-foreground">{rangeProblem}</p>
      : <>
        <DataTable state={state} rows={state.data?.content} rowKey={log => log.id} caption="Nhật ký thao tác, mới nhất ở trên"
          empty="Không có thao tác nào phù hợp. Hãy đổi hoặc xóa bộ lọc." columns={[
            { head: 'Thời điểm', nowrap: true, cell: log => formatDateTime(log.createdAt) },
            { head: 'Người thực hiện', cell: log => log.userId ? <span className="break-all">{auditActorText(log)}</span> : <span className="text-muted-foreground">Hệ thống</span> },
            { head: 'Hành động', cell: log => <span className="grid gap-0.5"><span>{auditActionLabel(log.action)}</span><span className="font-mono text-xs text-muted-foreground break-all">{log.action}</span></span> },
            { head: 'Đối tượng', cell: log => <EntityCell log={log} /> },
            { head: 'Chi tiết', cell: log => <Button type="button" size="sm" variant="outline" className="max-sm:h-11" aria-label={`Xem chi tiết: ${auditActionLabel(log.action)} lúc ${formatDateTime(log.createdAt)}`} onClick={() => setOpen(log)}>Xem</Button> },
          ]} />
        {state.data && <Pagination page={state.data.page} totalPages={state.data.totalPages} totalElements={state.data.totalElements} onPage={next => update({ page: String(next) })} />}
      </>}
    {open && <AuditDetail log={open} close={() => setOpen(null)} />}
  </>
}

function EntityCell({ log }: { log: AuditLog }) {
  return <span className="grid gap-0.5">
    <span>{auditEntityLabel(log.entityType)}{log.targetLabel ? <span className="text-muted-foreground"> · {log.targetLabel}</span> : null}</span>
    <span className="font-mono text-xs text-muted-foreground break-all">{log.entityId}</span>
  </span>
}

/** Centred window, as the forms: the row's facts and the state before / after as recorded. */
function AuditDetail({ log, close }: { log: AuditLog; close: () => void }) {
  const before = auditValueText(log.oldValue)
  const after = auditValueText(log.newValue)
  const changed = auditChangedKeys(log.oldValue, log.newValue)
  const path = auditEntityPath(log)
  const { onCloseAutoFocus } = useReturnFocus()
  return <Sheet open onOpenChange={value => { if (!value) close() }}>
    <SheetContent side="center" className="gap-0 p-0 motion-reduce:animate-none!" onCloseAutoFocus={onCloseAutoFocus}>
      <header className="border-b px-6 py-4 pr-14 max-sm:px-4 max-sm:pr-14">
        <SheetTitle className="text-xl leading-7">{auditActionLabel(log.action)}</SheetTitle>
        <SheetDescription className="mt-1">{formatDateTime(log.createdAt)} · {auditActorText(log)}</SheetDescription>
      </header>
      <div className="grid min-h-0 flex-1 gap-4 overflow-y-auto px-6 py-5 text-[14px] max-sm:px-4">
        <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1.5 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]">
          <dt className="text-muted-foreground">Mã hành động</dt><dd className="font-mono break-all">{log.action}</dd>
          <dt className="text-muted-foreground">Đối tượng</dt><dd>{auditEntityLabel(log.entityType)}{log.targetLabel ? ` · ${log.targetLabel}` : ''}</dd>
          <dt className="text-muted-foreground">Mã đối tượng</dt>
          <dd className="font-mono break-all">{log.entityId}</dd>
          <dt className="text-muted-foreground">Người thực hiện</dt><dd className="break-all">{auditActorText(log)}</dd>
          <dt className="text-muted-foreground">Địa chỉ IP</dt><dd className="font-mono">{log.ipAddress || '—'}</dd>
          <dt className="text-muted-foreground">Mã nhật ký</dt><dd className="font-mono text-xs break-all">{log.id}</dd>
        </dl>
        {path && <OpenButton to={path} label={`Mở ${auditEntityLabel(log.entityType).toLowerCase()} ${log.entityId}`}>Mở {auditEntityLabel(log.entityType).toLowerCase()}</OpenButton>}
        {changed.length > 0 && <p className="text-[13px]"><span className="text-muted-foreground">Trường thay đổi: </span><span className="font-mono">{changed.join(', ')}</span></p>}
        <div className="grid grid-cols-2 items-start gap-4 max-sm:grid-cols-1">
          <section aria-label="Trước khi thay đổi" className="grid min-w-0 gap-1.5">
            <h3 className="text-[13px] font-medium">Trước khi thay đổi</h3>
            {before ? <pre className={PRE}>{before}</pre> : <p className="text-[13px] text-muted-foreground">Không ghi lại.</p>}
          </section>
          <section aria-label="Sau khi thay đổi" className="grid min-w-0 gap-1.5">
            <h3 className="text-[13px] font-medium">Sau khi thay đổi</h3>
            {after ? <pre className={PRE}>{after}</pre> : <p className="text-[13px] text-muted-foreground">Không ghi lại.</p>}
          </section>
        </div>
      </div>
    </SheetContent>
  </Sheet>
}

export default AuditLogsPage
