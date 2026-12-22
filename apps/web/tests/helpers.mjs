export function makeToken(claims = {}, expOffsetSeconds = 3600) {
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url')
  const payload = { sub: '11111111-1111-4111-8111-111111111111', email: 'user@example.test', roles: ['ROLE_ADMIN'], iat: Math.floor(Date.now() / 1000), exp: Math.floor(Date.now() / 1000) + expOffsetSeconds, ...claims }
  return `${encode({ alg: 'HS256', typ: 'JWT' })}.${encode(payload)}.signature`
}
export function jsonResponse(status, body) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
}

/**
 * A tiny PNG (signature + IHDR with the given size) the mock media pipeline accepts; `seed` changes the bytes so two
 * photos are not flagged as duplicates of each other.
 */
export function pngBlob(width = 4, height = 3, seed = 0) {
  const bytes = new Uint8Array(33 + 8)
  bytes.set([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52])
  const view = new DataView(bytes.buffer)
  view.setUint32(16, width)
  view.setUint32(20, height)
  view.setUint32(33, seed >>> 0)
  view.setUint32(37, Math.floor(Math.random() * 0xffffffff))
  return new Blob([bytes], { type: 'image/png' })
}
/**
 * Backend #82: the photos a submission needs (AT_MACHINE by the caller — the assignee —, BEFORE for MAINTENANCE, AFTER) and
 * every required checklist item ticked with its photo, so POST /complete passes the evidence rules. Needs the mock.
 */
export async function addEvidence(workOrderId) {
  const { workOrderEvidenceApi, workOrdersApi } = await import('../src/api/resources.ts')
  const order = await workOrdersApi.get(workOrderId)
  await workOrderEvidenceApi.uploadAttachment(workOrderId, { file: pngBlob(), phase: 'AT_MACHINE' })
  if (order.type === 'MAINTENANCE') await workOrderEvidenceApi.uploadAttachment(workOrderId, { file: pngBlob(), phase: 'BEFORE' })
  for (const item of order.checklist ?? []) {
    if (item.required && !item.checked) await workOrderEvidenceApi.checkItem(workOrderId, item.id, { checked: true })
    if (item.photoRequired) await workOrderEvidenceApi.uploadAttachment(workOrderId, { file: pngBlob(), phase: 'CHECKLIST', checklistItemId: item.id })
  }
  await workOrderEvidenceApi.uploadAttachment(workOrderId, { file: pngBlob(), phase: 'AFTER' })
}
