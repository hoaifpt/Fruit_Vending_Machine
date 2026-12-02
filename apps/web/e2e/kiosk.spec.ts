// Kiosk /buy at the machine's 1280x800 screen, light theme (project "kiosk"), on the mock kiosk API (FM5, screens K1–K8).
// The mock plays the backend: `?scenario=` picks machine/dispense states and window.__freshvendMock.payKioskOrder()
// plays the verified payment webhook, so "PAID ≤ 3 s after the webhook" can be timed. Real API: BE M2 / 3.3 (30/11).
// Backend #78: `--mode mock` keeps a dev fallback key (mock-kiosk-key) so the purchase tests start on the catalog; the
// pairing tests switch it off first (as an unpaired tablet) and pair with a code from window.__fvMock.createPairingCode().
import { expect, test } from '@playwright/test'
import type { Page } from '@playwright/test'
import { auditScreen } from './support.ts'

const KIOSK = [{ name: '1280x800', width: 1280, height: 800 }]
/** Order + payment + client-side QR render; generous because the full suite runs 3 browsers at once on one machine. */
const QR_TIMEOUT = 20_000

async function openKiosk(page: Page, query = '') {
  await page.goto(`/buy${query}`)
  await expect(page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })).toBeVisible()
}

/** Picks the first product and waits for its QR. */
async function buyFirst(page: Page) {
  await page.locator('.buy-product').first().click()
  await expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toBeVisible({ timeout: QR_TIMEOUT })
}

/** Every visible control on the current screen is at least 64 px tall (kiosk touch target). */
async function expectTouchTargets(page: Page, screen: string) {
  const buttons = page.getByRole('button')
  await expect(buttons.first()).toBeVisible()
  for (const button of await buttons.all()) {
    if (!(await button.isVisible())) continue
    const box = await button.boundingBox()
    if (box) expect(box.height, `${screen}: "${(await button.innerText()).trim()}"`).toBeGreaterThanOrEqual(64)
  }
}

/** A tablet that was never paired: no stored key and the dev fallback key switched off (src/kiosk/pairing.ts). */
async function asUnpairedTablet(page: Page) {
  await page.addInitScript(() => { try { if (!localStorage.getItem('fv-kiosk-key')) localStorage.setItem('fv-kiosk-dev-key-off', '1') } catch { /* storage blocked */ } })
}
const pairingCode = (page: Page) => page.evaluate(() => (window as unknown as { __fvMock: { createPairingCode: () => string } }).__fvMock.createPairingCode())
/** The setup screen at the kiosk size and on a tablet / phone width: nothing overflows. */
const SETUP_VIEWPORTS = [...KIOSK, { name: '768', width: 768, height: 1024 }, { name: '390', width: 390, height: 844 }]

const pay = (page: Page) => page.evaluate(() => (window as unknown as { __freshvendMock: { payKioskOrder: () => string | null } }).__freshvendMock.payKioskOrder())

test('K1: danh mục và màn thanh toán QR ở 1280×800', async ({ page }, testInfo) => {
  await openKiosk(page, '?scenario=pending&incident=on')
  const heading = page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })
  await auditScreen(page, testInfo, 'kiosk-catalog', 'light', () => expect(heading).toBeVisible(), KIOSK)
  // Large touch targets: product cards, help and the incident corner button.
  await expect(page.locator('.buy-product')).toHaveCount(2)
  await expectTouchTargets(page, 'danh mục')
  // The card shows the server price of the box that will be sold, and the payment screen charges that same total.
  const card = page.locator('.buy-product').first()
  const price = (await card.locator('strong').innerText()).trim()
  await expect(card).toContainText('1 hộp')
  await buyFirst(page)
  await expect(page.locator('.buy-pay-total dd')).toHaveText(price)
  await expect(page.locator('.buy-qr-amount strong')).toHaveText(price)
  await auditScreen(page, testInfo, 'kiosk-payment', 'light', () => expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toBeVisible(), KIOSK)
  await expectTouchTargets(page, 'màn QR')
  await page.getByRole('button', { name: 'Hủy đơn và chọn lại' }).click()
  await expect(page.getByRole('dialog', { name: 'Hủy đơn hàng?' })).toBeVisible()
  await expectTouchTargets(page, 'dialog hủy')
  await page.getByRole('button', { name: 'Xác nhận hủy đơn' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Đơn hàng đã hủy' })).toBeVisible()
  await expectTouchTargets(page, 'màn đã hủy')
})

test('K1: sản phẩm không có ảnh dùng hình trung tính, không mượn ảnh trái cây khác; đồng hồ không vượt thời hạn giữ', async ({ page }) => {
  // Seed products have no imageUrl (src/api/mock/seed.ts): every card shows the same neutral placeholder.
  await openKiosk(page)
  const sources = await page.locator('.buy-product img').evaluateAll(images => images.map(image => image.getAttribute('src') ?? ''))
  expect(sources.length).toBeGreaterThan(0)
  // The small SVG is inlined by Vite as a data URI (or served as product-placeholder*.svg): one and the same image.
  const placeholder = /^data:image\/svg\+xml|product-placeholder/
  for (const src of sources) {
    expect(src).toMatch(placeholder)
    expect(src).not.toMatch(/orange-mark|fruit-still-life|\.webp/)
  }
  expect(new Set(sources).size).toBe(1)
  await buyFirst(page)
  await expect(page.locator('.buy-pay-product img')).toHaveAttribute('src', sources[0])
  // The mock holds 5 minutes: the countdown starts at 5:00 at most, never 5:01.
  const shown = (await page.getByRole('timer').locator('strong').innerText()).trim()
  const [minutes, seconds] = shown.split(':').map(Number)
  expect(minutes * 60 + seconds).toBeLessThanOrEqual(300)
  // No Mock Pay button without VITE_DEV_MOCK_WEBHOOK_SECRET (and never for the mock layer's own QR).
  await expect(page.getByRole('button', { name: /Mock Pay/ })).toHaveCount(0)
})

test('K1: chọn món chỉ bằng bàn phím', async ({ page }) => {
  await openKiosk(page, '?scenario=pending')
  await page.locator('.buy-product').first().focus()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toBeVisible({ timeout: QR_TIMEOUT })
})

for (const [scenario, title, next, screen] of [
  ['maintenance', 'Máy đang bảo trì', 'Máy sẽ mở bán lại ngay khi bảo trì xong', 'kiosk-maintenance'],
  ['network', 'Máy đang mất kết nối', 'Máy tự kết nối lại sau mỗi 15 giây', 'kiosk-offline'],
  // Backend #78: a refused key (401) opens the technician's setup screen; customers are told to call staff.
  ['401', 'Cài đặt máy', 'Khách hàng: máy chưa bán được lúc này', 'kiosk-setup-rejected'],
  ['empty', 'Máy đã hết hàng', 'Nhân viên sẽ sớm nạp thêm', 'kiosk-sold-out'],
] as const) {
  test(`K7: trạng thái máy "${title}" có lời giải thích và bước tiếp theo`, async ({ page }, testInfo) => {
    await page.goto(`/buy?scenario=${scenario}`)
    await auditScreen(page, testInfo, screen, 'light', () => expect(page.getByRole('heading', { level: 1, name: title })).toBeVisible(), KIOSK)
    await expect(page.getByText(next)).toBeVisible()
  })
}

test('K2 → K3 → K4: thấy đã thanh toán ≤ 3 giây sau webhook, rồi nhả hàng và cảm ơn', async ({ page }, testInfo) => {
  await openKiosk(page, '?scenario=pending')
  await buyFirst(page)
  await expect(page.getByRole('timer')).toContainText(/^Thời gian còn lại\s*[45]:\d\d$/)
  const orderCode = (await page.locator('.buy-pay-code strong').innerText()).trim()
  const paidAt = Date.now()
  expect(await pay(page)).toBe(orderCode)
  await expect(page.getByRole('heading', { level: 1, name: /Đang gửi lệnh nhả hàng|Máy đang nhả hàng/ })).toBeVisible({ timeout: 3_000 })
  const seenAfter = Date.now() - paidAt
  testInfo.annotations.push({ type: 'PAID sau webhook', description: `${seenAfter} ms` })
  expect(seenAfter).toBeLessThanOrEqual(3_000)
  await expect(page.locator('.buy-order-code strong')).toHaveText(orderCode)
  await auditScreen(page, testInfo, 'kiosk-dispensing', 'light', () => expect(page.getByRole('heading', { level: 1, name: 'Máy đang nhả hàng' })).toBeVisible(), KIOSK)
  await auditScreen(page, testInfo, 'kiosk-thanks', 'light', () => expect(page.getByRole('heading', { level: 1, name: 'Mời bạn lấy trái cây' })).toBeVisible({ timeout: 10_000 }), KIOSK)
  await expect(page.locator('.buy-order-code strong')).toHaveText(orderCode)
  await expect(page.getByText(/Tự về màn hình chính sau (\d|1[0-2]) giây/)).toBeVisible()
  await expectTouchTargets(page, 'màn cảm ơn')
})

test('K5: nhả lỗi hiện mã đơn to và giữ màn hình đủ lâu', async ({ page }, testInfo) => {
  await openKiosk(page, '?scenario=dispense-failed')
  await buyFirst(page)
  const orderCode = (await page.locator('.buy-pay-code strong').innerText()).trim()
  await pay(page)
  await auditScreen(page, testInfo, 'kiosk-dispense-failed', 'light', () => expect(page.getByRole('heading', { level: 1, name: 'Máy chưa nhả được hàng' })).toBeVisible({ timeout: 10_000 }), KIOSK)
  const code = page.locator('.buy-order-code-large strong')
  await expect(code).toHaveText(orderCode)
  expect(parseFloat(await code.evaluate(element => getComputedStyle(element).fontSize))).toBeGreaterThanOrEqual(40)
  await expect(page.getByText(/Tự về màn hình chính sau (5\d|60) giây/)).toBeVisible()
  await expectTouchTargets(page, 'màn nhả lỗi')
})

test('K3: nhả hàng lâu bất thường thì giải thích thay vì quay mãi', async ({ page }) => {
  await page.clock.install()
  await openKiosk(page, '?scenario=dispense-slow')
  await buyFirst(page)
  await pay(page)
  await expect(page.getByRole('heading', { level: 1, name: 'Máy đang nhả hàng' })).toBeVisible({ timeout: 10_000 })
  await expect(page.getByText('Máy đang xử lý lâu hơn bình thường.')).toHaveCount(0)
  await page.clock.fastForward(46_000)
  await expect(page.getByText('Máy đang xử lý lâu hơn bình thường.')).toBeVisible()
  await expect(page.locator('.buy-order-code-large strong')).toBeVisible()
  // No report at all from the machine: after 2.5 minutes the kiosk stops waiting and keeps the order code on screen.
  await page.clock.fastForward(105_000)
  await expect(page.getByRole('heading', { level: 1, name: 'Máy chưa báo kết quả nhả hàng' })).toBeVisible()
  await expect(page.locator('.buy-order-code-large strong')).toBeVisible()
})

test('K6: hủy đơn nói rõ chưa bị trừ tiền', async ({ page }, testInfo) => {
  await openKiosk(page, '?scenario=pending')
  await buyFirst(page)
  await page.getByRole('button', { name: 'Hủy đơn và chọn lại' }).click()
  const dialog = page.getByRole('dialog', { name: 'Hủy đơn hàng?' })
  await expect(dialog).toContainText('Bạn chưa bị trừ tiền')
  await dialog.getByRole('button', { name: 'Xác nhận hủy đơn' }).click()
  await auditScreen(page, testInfo, 'kiosk-cancelled', 'light', () => expect(page.getByRole('heading', { level: 1, name: 'Đơn hàng đã hủy' })).toBeVisible(), KIOSK)
  await expect(page.getByText('Bạn chưa bị trừ tiền.')).toBeVisible()
})

test('K6: hết giờ giữ hàng nói rõ chưa bị trừ tiền', async ({ page }, testInfo) => {
  await page.clock.install()
  await openKiosk(page, '?scenario=pending')
  await buyFirst(page)
  // Nobody touches the kiosk while paying on the phone: a live QR is never cancelled by the idle timer, only by its
  // reservation deadline.
  await page.clock.fastForward(150_000)
  await expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toBeVisible()
  await expect(page.getByRole('timer')).toContainText(/[23]:\d\d/)
  await page.clock.fastForward(155_000)
  // The clock keeps running in real time, so the screen is checked before its 10-second automatic return.
  await auditScreen(page, testInfo, 'kiosk-expired', 'light', () => expect(page.getByRole('heading', { level: 1, name: 'Đơn hàng đã hết hạn' })).toBeVisible({ timeout: 10_000 }), KIOSK)
  await expect(page.getByText('Bạn chưa bị trừ tiền.')).toBeVisible()
})

test('K6b: hết giờ mà máy chủ chưa kịp hủy đơn: kiosk tự hủy và quay về danh mục, không kẹt ở màn QR', async ({ page }) => {
  await page.clock.install()
  await openKiosk(page, '?scenario=no-sweep')
  await buyFirst(page)
  await expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toBeVisible()
  // Past the 5-minute hold plus the 5-second grace: the server still says PENDING_PAYMENT (no sweep).
  await page.clock.fastForward(5 * 60_000 + 10_000)
  await expect(page.getByRole('heading', { level: 1, name: /Đơn hàng đã (hết hạn|hủy)/ })).toBeVisible({ timeout: 10_000 })
  await expect(page.getByText('Bạn chưa bị trừ tiền.')).toBeVisible()
  await page.clock.fastForward(15_000)
  await expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toHaveCount(0)
})

test('K8: nút Báo sự cố hiện mặc định (FE 8.3), tắt được bằng cờ; QR mở link báo sự cố do máy chủ cấp (token của máy)', async ({ page }, testInfo) => {
  // The off state stays reachable (VITE_KIOSK_INCIDENT_REPORT=false, or ?incident=off with the mock).
  await openKiosk(page, '?incident=off')
  await expect(page.getByRole('button', { name: 'Báo sự cố' })).toHaveCount(0)

  await openKiosk(page)
  await page.getByRole('button', { name: 'Báo sự cố' }).click()
  const dialog = page.getByRole('dialog', { name: 'Báo sự cố với máy' })
  await auditScreen(page, testInfo, 'kiosk-incident', 'light', () => expect(dialog.getByRole('img', { name: /báo sự cố/ })).toBeVisible(), KIOSK)
  const origin = new URL(page.url()).origin
  await expect(dialog.locator('.buy-incident-url')).toHaveText(`${origin}/report/mock-report-token-dev-machine-01`)
  await dialog.getByRole('button', { name: 'Đóng' }).click()
  await expect(dialog).toBeHidden()
})

test('K-07 (FE 8.3): máy chưa nhả được hàng thì có QR báo sự cố mang sẵn mã đơn', async ({ page }) => {
  await openKiosk(page, '?scenario=dispense-failed')
  await buyFirst(page)
  const orderCode = (await page.locator('.buy-pay-code strong').innerText()).trim()
  await pay(page)
  await expect(page.getByRole('heading', { level: 1, name: 'Máy chưa nhả được hàng' })).toBeVisible({ timeout: 10_000 })
  const inline = page.getByRole('button', { name: 'Quét mã QR báo sự cố' })
  await expect(inline).toBeVisible()
  await expectTouchTargets(page, 'màn nhả lỗi có nút sự cố')
  // The whole result (order code and both actions) fits the 1280x800 screen without scrolling.
  for (const locator of [page.locator('.buy-order-code-large'), inline, page.getByRole('button', { name: 'Tôi đã ghi lại mã đơn' })]) {
    const box = await locator.boundingBox()
    expect(box && box.y + box.height).toBeLessThanOrEqual(800)
  }
  await inline.click()
  const dialog = page.getByRole('dialog', { name: 'Báo sự cố với máy' })
  await expect(dialog.getByRole('img', { name: /báo sự cố/ })).toBeVisible()
  await expect(dialog).toContainText(`mã đơn ${orderCode}`)
  const origin = new URL(page.url()).origin
  await expect(dialog.locator('.buy-incident-url')).toHaveText(`${origin}/report/mock-report-token-dev-machine-01?order=${orderCode}`)
  await dialog.getByRole('button', { name: 'Đóng' }).click()
  await expect(inline).toBeFocused()
})

test('#78: ghép lần đầu bằng mã một lần, mã sai báo rõ, khóa lưu trên máy và không hiện ra', async ({ page }, testInfo) => {
  await asUnpairedTablet(page)
  await page.goto('/buy')
  const heading = page.getByRole('heading', { level: 1, name: 'Cài đặt máy' })
  await auditScreen(page, testInfo, 'kiosk-setup', 'light', () => expect(heading).toBeVisible(), SETUP_VIEWPORTS)
  await page.setViewportSize({ width: 1280, height: 800 })
  await expect(page.getByText('Khách hàng: máy chưa bán được lúc này')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Báo sự cố' })).toHaveCount(0)
  await expectTouchTargets(page, 'màn ghép')
  const codeInput = page.getByLabel('Mã ghép')
  const button = page.getByRole('button', { name: 'Ghép máy' })
  // Incomplete code: checked before any request.
  await codeInput.fill('k7q')
  await button.click()
  await expect(page.getByRole('alert')).toContainText('Mã ghép gồm 8 ký tự')
  // A wrong code: the same message for every bad code, focus back on the code.
  await codeInput.fill('zzzz9999')
  await expect(codeInput).toHaveValue('ZZZZ-9999')
  await button.click()
  await expect(page.getByRole('alert')).toHaveText('Mã không đúng hoặc đã hết hạn. Tạo mã mới trên trang quản trị.')
  await expect(codeInput).toBeFocused()
  // The code from the admin, typed in lower case without the dash.
  const code = await pairingCode(page)
  await codeInput.fill(code.replace('-', '').toLowerCase())
  await expect(codeInput).toHaveValue(code)
  await page.getByLabel('Tên thiết bị').fill('Tablet sảnh A')
  await button.click()
  await expect(page.getByRole('heading', { level: 1, name: 'Đã ghép với máy DEV-MACHINE-01' })).toBeVisible()
  await expect(page.getByText('Tablet sảnh A')).toBeVisible()
  const key = await page.evaluate(() => localStorage.getItem('fv-kiosk-key'))
  expect(key).toMatch(/^fvk_/)
  expect(await page.content()).not.toContain(key!)
  await page.getByRole('button', { name: 'Bắt đầu bán hàng' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })).toBeVisible()
  // The paired key survives a reload.
  await page.reload()
  await expect(page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })).toBeVisible()
  await expect(page.locator('.buy-machine strong')).toHaveText('Máy DEV-MACHINE-01')
})

test('#78: tải lại trang giữa chừng vẫn tiếp tục đúng đơn (QR, rồi đang nhả hàng)', async ({ page }) => {
  await openKiosk(page, '?scenario=pending')
  await buyFirst(page)
  const orderCode = (await page.locator('.buy-pay-code strong').innerText()).trim()
  const amount = (await page.locator('.buy-pay-total dd').innerText()).trim()
  await page.reload()
  await expect(page.getByRole('img', { name: /Mã QR thanh toán/ })).toBeVisible({ timeout: QR_TIMEOUT })
  await expect(page.locator('.buy-pay-code strong')).toHaveText(orderCode)
  await expect(page.locator('.buy-pay-total dd')).toHaveText(amount)
  await expect(page.getByRole('timer')).toContainText(/^Thời gian còn lại\s*[0-4]:\d\d$/)
  // Paid, the machine dispenses slowly: a reload shows the dispensing screen of that order, never the catalog.
  await page.goto('/buy?scenario=dispense-slow')
  // The QR again (or, if the simulated webhook already paid it, the dispensing screen) of the same order.
  await expect(page.locator('.buy-pay-code strong, .buy-order-code strong')).toHaveText(orderCode, { timeout: QR_TIMEOUT })
  await pay(page)
  await expect(page.getByRole('heading', { level: 1, name: /Đang gửi lệnh nhả hàng|Máy đang nhả hàng/ })).toBeVisible({ timeout: 5_000 })
  await page.reload()
  await expect(page.getByRole('heading', { level: 1, name: /Đang gửi lệnh nhả hàng|Máy đang nhả hàng/ })).toBeVisible()
  await expect(page.locator('.buy-order-code strong')).toHaveText(orderCode)
})

test('#78: cử chỉ ẩn mở cài đặt máy; bỏ ghép thu hồi khóa và về màn ghép, tải lại vẫn chưa ghép', async ({ page }, testInfo) => {
  await openKiosk(page)
  // Five taps on the logo (a customer never sees a button for this).
  const brand = page.locator('.buy-brand')
  for (let n = 0; n < 5; n += 1) await brand.click()
  const heading = page.getByRole('heading', { level: 1, name: 'Cài đặt máy' })
  await auditScreen(page, testInfo, 'kiosk-settings', 'light', () => expect(heading).toBeVisible(), SETUP_VIEWPORTS)
  await page.setViewportSize({ width: 1280, height: 800 })
  const info = page.locator('.buy-setup-info')
  await expect(info).toContainText('DEV-MACHINE-01')
  await expect(info).toContainText('Quản trị viên cấp khóa')
  await expectTouchTargets(page, 'cài đặt máy')
  // Back to selling, then the keyboard alternative for technicians.
  await page.getByRole('button', { name: 'Quay lại bán hàng' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })).toBeVisible()
  await page.keyboard.press('Control+Alt+K')
  await expect(heading).toBeVisible()
  await page.getByRole('button', { name: 'Bỏ ghép' }).click()
  const dialog = page.getByRole('dialog', { name: 'Bỏ ghép máy này?' })
  await expect(dialog).toContainText('ngừng bán hàng ngay')
  await dialog.getByRole('button', { name: 'Giữ nguyên' }).click()
  await expect(dialog).toBeHidden()
  await page.getByRole('button', { name: 'Bỏ ghép' }).click()
  await dialog.getByRole('button', { name: 'Xác nhận bỏ ghép' }).click()
  await expect(heading).toBeVisible()
  await expect(page.getByText(/Đã bỏ ghép/)).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('fv-kiosk-key'))).toBeNull()
  await page.reload()
  await expect(heading).toBeVisible()
  await expect(page.getByLabel('Mã ghép')).toBeVisible()
})

test('#78: nhấn giữ logo 5 giây cũng mở cài đặt; "Ghép lại" thay khóa', async ({ page }) => {
  await page.clock.install()
  await openKiosk(page)
  const box = (await page.locator('.buy-brand').boundingBox())!
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
  await page.mouse.down()
  await page.clock.fastForward(5_100)
  await page.mouse.up()
  await expect(page.getByRole('heading', { level: 1, name: 'Cài đặt máy' })).toBeVisible()
  await page.getByRole('button', { name: 'Ghép lại' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Ghép lại máy' })).toBeVisible()
  await page.getByRole('button', { name: 'Hủy, giữ khóa hiện tại' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Cài đặt máy' })).toBeVisible()
  await page.getByRole('button', { name: 'Ghép lại' }).click()
  await page.getByLabel('Mã ghép').fill(await pairingCode(page))
  await page.getByRole('button', { name: 'Ghép máy' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Đã ghép với máy DEV-MACHINE-01' })).toBeVisible()
  // Starts selling by itself after the confirmation.
  await page.clock.fastForward(11_000)
  await expect(page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })).toBeVisible()
})

test('#78: 429 khi tạo đơn: câu thân thiện, chờ Retry-After rồi mới cho chọn lại', async ({ page }) => {
  await page.clock.install()
  await openKiosk(page, '?scenario=rate-limit')
  await buyFirst(page)
  await page.getByRole('button', { name: 'Hủy đơn và chọn lại' }).click()
  await page.getByRole('dialog', { name: 'Hủy đơn hàng?' }).getByRole('button', { name: 'Xác nhận hủy đơn' }).click()
  await page.getByRole('button', { name: 'Về danh sách sản phẩm' }).click()
  await expect(page.getByRole('heading', { level: 1, name: 'Chạm để chọn sản phẩm' })).toBeVisible()
  await page.locator('.buy-product').first().click()
  await expect(page.getByRole('alert')).toContainText('Máy đang nhận quá nhiều đơn trong một phút. Bạn chưa bị trừ tiền.')
  await expect(page.locator('.buy-product').first()).toBeDisabled()
  await page.clock.fastForward(21_000)
  await expect(page.locator('.buy-product').first()).toBeEnabled()
  await expect(page.getByText('Máy đang nhận quá nhiều đơn')).toHaveCount(0)
  await buyFirst(page)
})
