// "Tạo lô hàng" (I1, BATCH_CREATE): the Sheet of the Lô hàng screen, also opened from "Tạo phiếu công việc" when a
// restock line has no batch with enough boxes (`productId` starts on that product). The expiry is checked against the
// manufacture time as it is typed.
import { useState } from 'react'
import { batchesApi } from '../api/resources.ts'
import { DateTimeFields } from '../components/ui/date-time-input.tsx'
import { FormField } from '../components/ui/form-field.tsx'
import { Input, NativeSelect } from '../components/ui/input.tsx'
import { NEW_BATCH, QUANTITY_TEXT, createBatchBody, describeSaveError, expiryHint, expiryMin, expiryProblem, parseQuantity, validateBatch } from './batches.ts'
import type { BatchValues } from './batches.ts'
import { FormSheet, useForm } from './kit.tsx'
import { useProductOptions } from './options.ts'

export function BatchSheet({ close, done, productId = '' }: { close: () => void; done: () => void; productId?: string }) {
  const products = useProductOptions(true)
  const form = useForm<BatchValues>({ ...NEW_BATCH, productId })
  const { values, errors } = form
  // Reference time of the hint and `min` (minute precision); checks on change and submit read the clock again.
  const [now] = useState(() => Date.now())
  // Read out by screen readers when a date change makes the expiry invalid (the field itself may not have focus).
  const [announced, setAnnounced] = useState('')
  const setError = (field: keyof BatchValues, message: string) =>
    form.setErrors(previous => ((previous[field] ?? '') === message ? previous : { ...previous, [field]: message }))
  function changeDate(field: 'manufacturedAt' | 'expiresAt', raw: string) {
    form.set(field)(raw)
    const next = { ...values, [field]: raw }
    // Expiry still empty: keep whatever it shows (e.g. "required" after a submit) instead of clearing it.
    if (field === 'manufacturedAt' && !next.expiresAt) return
    const problem = expiryProblem(next.manufacturedAt, next.expiresAt, Date.now())
    setError('expiresAt', problem)
    setAnnounced(problem)
  }
  function leaveQuantity() {
    if (!values.quantity.trim()) return
    if (parseQuantity(values.quantity) === undefined) setError('quantity', QUANTITY_TEXT)
  }

  return <FormSheet title="Tạo lô hàng" submitLabel="Tạo lô" successMessage="Đã tạo lô hàng" successDescription={null} close={close} onFieldErrors={form.setErrors}
    onSubmit={async () => {
      const problems = validateBatch(values, Date.now())
      if (Object.keys(problems).length) form.fail(problems)
      try { await batchesApi.create(createBatchBody(values, Date.now())) } catch (error) { throw describeSaveError(error) }
      done()
    }}>
    <FormField label="Sản phẩm" required error={errors.productId} hint={products.length ? 'Chỉ sản phẩm đang bán mới tạo lô được.' : 'Chưa có sản phẩm đang bán nào để tạo lô.'} className="mb-4">
      <NativeSelect value={values.productId} onChange={event => form.set('productId')(event.target.value)}>
        <option value="">Chọn sản phẩm…</option>
        {products.map(option => <option key={option.value} value={option.value}>{option.label}</option>)}
      </NativeSelect></FormField>
    <div className="grid grid-cols-2 gap-x-3 max-[480px]:grid-cols-1">
      <DateTimeFields label="Sản xuất ngày" required error={errors.manufacturedAt} className="col-span-full mb-4"
        value={values.manufacturedAt} onChange={value => changeDate('manufacturedAt', value)} />
      <DateTimeFields label="Hạn dùng ngày" required error={errors.expiresAt} hint={expiryHint(values.manufacturedAt, now)} className="col-span-full mb-4"
        value={values.expiresAt} min={expiryMin(values.manufacturedAt, now)} defaultTime="23:59" onChange={value => changeDate('expiresAt', value)} />
    </div>
    <FormField label="Số lượng khai báo (hộp)" required error={errors.quantity} className="mb-4">
      <Input value={values.quantity} inputMode="numeric" autoComplete="off" onChange={event => form.set('quantity')(event.target.value)} onBlur={leaveQuantity} /></FormField>
    <p className="sr-only" aria-live="polite">{announced ? `Hạn dùng: ${announced}` : ''}</p>
  </FormSheet>
}
