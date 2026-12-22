// ko 16/12/2026: before a RESTOCK work order is made, each line tells which batch it will load from and whether that
// batch still has the planned boxes, so the planner adds a batch now instead of the staff member being stopped at the
// machine ("Lô … không còn đủ hộp"). Read from GET /inventory/batch-stock (INVENTORY_READ); without it nothing shows.
import { useState } from 'react'
import { AlertTriangle } from 'lucide-react'
import { inventoryApi } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { NativeSelect } from '../components/ui/input.tsx'
import { formatDate } from '../lib/format.ts'
import { BatchSheet } from './batch-sheet.tsx'
import { bowls, expiresToday, lineSupply, supplyBatches } from './restock.ts'
import { useApi } from './useApi.ts'
import { useSession } from './useSession.ts'

/**
 * Batch of one planned line. `choose` (manual lines only) sets the batch the line loads from; `reduce` lowers the
 * planned boxes to what the batches hold. Without `choose` the server picks the first expiring batch (FEFO).
 */
export function LineSupply({ productId, productName, quantity, batchId = '', label, choose, reduce, manual }: {
  productId: string; productName?: string; quantity: number | undefined; batchId?: string
  /** Accessible name of the "Lô hàng" choice (shown with `choose`). */
  label?: string
  choose?: (batchId: string) => void; reduce?: (quantity: number) => void
  /** Suggestion lines: switch to "Tự chọn" with this line, where a batch can be chosen. */
  manual?: () => void
}) {
  const { can } = useSession()
  const allowed = can('INVENTORY_READ')
  const load = (signal?: AbortSignal) => inventoryApi.batchStock({ productId, page: 0, size: 100, sort: 'expiresAt,asc' }, signal)
  const state = useApi(signal => allowed && productId ? load(signal) : Promise.resolve(undefined), `line-supply|${productId}|${allowed}`)
  const [adding, setAdding] = useState(false)
  const supply = state.data ? lineSupply(state.data.content, quantity, batchId) : undefined
  // A batch just made in "Nhập lô mới" that covers the line is used for it (manual lines); the figures are read again.
  async function added() {
    const page = await load().catch(() => undefined)
    const next = page && lineSupply(page.content, quantity, batchId)
    if (next?.better && choose) choose(next.better.id)
    state.reload()
  }
  if (!allowed || !productId || !state.data || !supply) return null
  const select = choose && <div className="sm:col-span-4"><NativeSelect aria-label={label ?? 'Lô hàng'} value={batchId} className="max-sm:h-11 max-sm:text-base" onChange={event => choose(event.target.value)}>
    <option value="">Lô: hệ thống tự chọn</option>
    {supplyBatches(state.data.content).map(row => <option key={row.id} value={row.id}>
      Lô {row.code} · HSD {formatDate(row.expiresAt)}{expiresToday(row) ? ' (hôm nay)' : ''} · còn {bowls(row.remaining)}
    </option>)}
  </NativeSelect></div>
  if (!quantity) return select || null
  const sheet = adding && <BatchSheet productId={productId} close={() => setAdding(false)} done={() => { void added() }} />
  const addButton = <Button type="button" variant="outline" size="sm" className="max-sm:h-11" onClick={() => setAdding(true)}>Nhập lô mới</Button>
  const { batch, short, better, today } = supply
  if (batch && !short) {
    return <>
      {select}
      {expiresToday(batch)
        ? <p role="alert" className="flex items-start gap-2 rounded-lg border border-amber-500/50 bg-amber-500/10 px-3 py-2 text-[13px] sm:col-span-4">
          <AlertTriangle aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-amber-600 dark:text-amber-400" />
          Lô {batch.code} hết hạn trong hôm nay: hộp chưa bán hết phải rút ra khi hết hạn.</p>
        : <p className="text-[13px] text-muted-foreground sm:col-span-4">Lô {batch.code} · HSD {formatDate(batch.expiresAt)} · còn {bowls(batch.remaining)}</p>}
    </>
  }
  const what = productName ?? 'sản phẩm này'
  const text = (!batch
    ? `Không còn lô ${what} nào dùng để nạp được.`
    : `Lô ${batch.code} (HSD ${formatDate(batch.expiresAt)}) chỉ còn ${batch.remaining}/${quantity} hộp.`)
    + (today ? ` Lô ${today.code} còn ${bowls(today.remaining)} nhưng hết hạn trong hôm nay nên hệ thống không tự chọn.` : '')
  return <>
    {select}
    <div role="alert" className="grid gap-2 rounded-lg border border-amber-500/50 bg-amber-500/10 px-3 py-2 text-[13px] sm:col-span-4">
      <p className="flex items-start gap-2"><AlertTriangle aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-amber-600 dark:text-amber-400" />{text}</p>
      <div className="flex flex-wrap gap-2">
        {better && choose && <Button type="button" size="sm" className="max-sm:h-11" onClick={() => choose(better.id)}>Dùng lô {better.code} (còn {bowls(better.remaining)})</Button>}
        {addButton}
        {batch && reduce && <Button type="button" variant="ghost" size="sm" className="max-sm:h-11" onClick={() => reduce(batch.remaining)}>Giảm còn {bowls(batch.remaining)}</Button>}
        {manual && <Button type="button" variant="ghost" size="sm" className="max-sm:h-11" onClick={manual}>Chọn lô khác (Tự chọn)</Button>}
      </div>
      {sheet}
    </div>
  </>
}
