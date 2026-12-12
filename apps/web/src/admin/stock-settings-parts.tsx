// ĐX-4 default low-stock threshold block of the inventory page: ADMIN only (GET/PUT /inventory-settings).
import { useState } from 'react'
import { ApiError } from '../api/client.ts'
import { inventorySettingsApi } from '../api/resources.ts'
import type { InventorySettings } from '../api/resources.ts'
import { Button } from '../components/ui/button.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input } from '../components/ui/input.tsx'
import { formatDateTime } from '../lib/format.ts'
import { FormSheet, useForm } from './kit.tsx'
import { STOCK_THRESHOLD_LIMITS, parseThreshold, thresholdText } from './stock-settings.ts'
import { errorMessage, useApi } from './useApi.ts'
import { useSession } from './useSession.ts'

const BOX = 'mb-4 flex flex-wrap items-start justify-between gap-3 rounded-lg border bg-muted/40 px-3.5 py-2.5 text-[13px]'

export function LowStockSetting() {
  const { roles } = useSession()
  const isAdmin = roles.includes('ADMIN')
  const state = useApi(signal => (isAdmin ? inventorySettingsApi.get(signal) : Promise.resolve(undefined)), `inventory-settings|${isAdmin}`)
  const [editing, setEditing] = useState(false)
  if (!isAdmin) return null
  const setting = state.data
  if (!setting && state.error instanceof ApiError && (state.error.status === 403 || state.error.status === 404)) return null
  return <section aria-labelledby="low-stock-setting-title" className={BOX}>
    <div className="grid min-w-0 gap-0.5">
      <h2 id="low-stock-setting-title" className="font-semibold">Ngưỡng “Ngăn sắp hết”</h2>
      {setting ? <>
        <p>{thresholdText(setting)}</p>
        <p className="text-muted-foreground">Ngăn có ngưỡng riêng (sửa ở Chi tiết máy, tab Ngăn) dùng ngưỡng riêng.{setting.updatedAt ? ` Cập nhật ${formatDateTime(setting.updatedAt)}${setting.updatedBy?.fullName ? ` bởi ${setting.updatedBy.fullName}` : ''}.` : ''}</p>
      </> : state.error
        ? <p role="alert" className="text-destructive">Không đọc được ngưỡng: {errorMessage(state.error)} <Button type="button" variant="link" className="h-auto p-0" onClick={state.reload}>Thử lại</Button></p>
        : <p className="text-muted-foreground">Đang tải ngưỡng…</p>}
    </div>
    {setting && <Button type="button" variant="outline" size="sm" className="max-sm:h-11" data-focus-key="low-stock-edit" onClick={() => setEditing(true)}>Sửa ngưỡng</Button>}
    {editing && setting && <ThresholdSheet setting={setting} close={() => setEditing(false)} saved={state.reload} />}
  </section>
}

function ThresholdSheet({ setting, close, saved }: { setting: InventorySettings; close: () => void; saved: () => void }) {
  const form = useForm({ threshold: String(setting.defaultLowStockThreshold) })
  const { values, errors } = form
  return <FormSheet title="Ngưỡng “Ngăn sắp hết” mặc định" submitLabel="Lưu ngưỡng" close={close} onFieldErrors={form.setErrors}
    successMessage="Đã lưu ngưỡng" successDescription={`Ngưỡng mặc định ${values.threshold.trim()} hộp`}
    description="Áp dụng cho mọi ngăn chưa có ngưỡng riêng, từ lần kiểm tra tồn kho tiếp theo."
    onSubmit={async () => {
      const parsed = parseThreshold(values.threshold)
      if (!parsed.ok) form.fail({ threshold: parsed.message })
      else {
        if (parsed.value === setting.defaultLowStockThreshold) throw new Error('Ngưỡng chưa đổi. Nhập số khác rồi bấm “Lưu ngưỡng”, hoặc bấm Hủy.')
        await inventorySettingsApi.update({ defaultLowStockThreshold: parsed.value })
        saved()
      }
    }}>
    <FormField label="Số hộp bán được còn lại" required error={errors.threshold} hint={`Số nguyên từ ${STOCK_THRESHOLD_LIMITS.min} đến ${STOCK_THRESHOLD_LIMITS.max}. Ví dụ 2: còn 2 hộp trở xuống thì báo.`}>
      <Input type="number" inputMode="numeric" min={STOCK_THRESHOLD_LIMITS.min} max={STOCK_THRESHOLD_LIMITS.max} step={1} value={values.threshold} className="max-sm:h-11 max-sm:text-base"
        onChange={event => form.set('threshold')(event.target.value)} />
    </FormField>
  </FormSheet>
}
