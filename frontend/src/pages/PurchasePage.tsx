// Kiosk /buy (FM5, screens K1–K8): catalog, machine states, QR payment, dispensing and the hidden incident button.
// The backend is the only source of order and payment state; this screen only maps GET /kiosk/orders/{id} to a view.
// Backend #78: the key comes from pairing with a one-time code (setup screen, reopened by a hidden gesture on the logo),
// an open order is resumed after a reload (GET /kiosk/orders/current), and 429 answers wait for Retry-After.
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { FormEvent, ReactNode, RefObject, SyntheticEvent } from 'react'
import QRCode from 'qrcode'
import { ApiError } from '../api/client'
import { kioskPairingApi } from '../api/resources'
import { Icon } from '../components/Icon'
import { BrandLogo } from '../components/BrandLogo'
import { configuredRealtimeAddress, createRealtime } from '../api/realtime'
import { createLiveTrigger } from '../lib/live-trigger'
import { configuredKioskKey, createKioskApi } from '../kiosk/api'
import type { KioskApi, KioskIdentity, KioskOrder, KioskProduct } from '../kiosk/api'
import {
  CATALOG_REFRESH_MS, COUNTDOWN_WARN_SECONDS, DISPENSE_FAILED_RETURN_MS, DISPENSE_SLOW_MS, DISPENSE_STUCK_MS, ENDED_RETURN_MS, MACHINE_STATE_COPY, PAID_REPORT_HOLD_MS, PAID_RETURN_MS,
  SERVICE_RETRY_MS, chargeOutcome, clockOffset, configuredSeconds, formatCountdown, holdSeconds, isResumable, machineStateOf, nextPollDelay, productFromOrder, productImage,
  secondsLeft, viewForOrder,
} from '../kiosk/flow'
import type { MachineState, OrderView } from '../kiosk/flow'
import { incidentReportConfig, reportLinkProblem, safeReportUrl } from '../kiosk/incident'
import {
  DEVICE_LABEL_MAX, HOLD_TO_OPEN_MS, createTapCounter, deviceStorage, forgetKioskKey, formatPairingInput, isCompletePairingCode, isRateLimited, issuedViaText,
  orderInProgress, pairingBody, refusedMachineState, pairingProblem, resolveKioskKey, retryAfterMs, storeKioskKey, waitSecondsLeft,
} from '../kiosk/pairing'
import { formatDateTime, formatMoney as money } from '../lib/format'
import { discountReasonText, lineView, orderDiscount, priceView } from '../lib/price'
// Neutral box drawing for a product without imageUrl: never another product's photo (a "Táo" card must not show oranges).
import placeholderImage from '../assets/product-placeholder.svg'

// Only the variables this screen reads, each by its full name: the whole `import.meta.env` object would carry every
// VITE_* value (also VITE_DEV_MOCK_WEBHOOK_SECRET) into the bundle.
const env: Record<string, string | undefined> = {
  VITE_KIOSK_PAYMENT_IDLE_SECONDS: import.meta.env.VITE_KIOSK_PAYMENT_IDLE_SECONDS,
  VITE_KIOSK_INCIDENT_REPORT: import.meta.env.VITE_KIOSK_INCIDENT_REPORT,
  VITE_API_MOCK: import.meta.env.VITE_API_MOCK,
}
const IDLE_SECONDS = configuredSeconds(env.VITE_KIOSK_PAYMENT_IDLE_SECONDS, 120)
/** After the reservation deadline, how long to wait for the server to report the expiry before cancelling ourselves. */
const EXPIRY_GRACE_MS = 5_000
// Demo button for the local backend's MOCK provider (PAYMENT_PROVIDER=MOCK): only in a dev server that has the MOCK webhook secret in
// VITE_DEV_MOCK_WEBHOOK_SECRET (.env.local); never in a production build, never with the value in the bundle.
const BACKEND_MOCK_PAY = import.meta.env.DEV ? !!import.meta.env.VITE_DEV_MOCK_WEBHOOK_SECRET?.trim() : false
/** After a successful pairing the kiosk shows the paired machine this long, then starts selling by itself. */
const PAIRED_CONTINUE_MS = 10_000

/** Why the pairing form is shown: never paired, stored key refused (401), technician re-pairs, or just unpaired. */
type SetupReason = 'none' | 'rejected' | 'repair' | 'unpaired'
type Screen =
  | { kind: 'booting' }
  | { kind: 'service'; state: MachineState }
  | { kind: 'setup'; mode: 'pair'; reason: SetupReason }
  | { kind: 'setup'; mode: 'settings' }
  | { kind: 'setup'; mode: 'paired'; identity: KioskIdentity | null; saved: boolean }
  | { kind: 'catalog' }
  | { kind: 'creating'; product: KioskProduct }
  | { kind: 'order'; product: KioskProduct; order: KioskOrder; view: OrderView }
  | { kind: 'dispensing'; product: KioskProduct; order: KioskOrder; phase: 'sending' | 'dispensing' }
  | { kind: 'paid'; product: KioskProduct; order: KioskOrder }
  | { kind: 'ended'; reason: 'cancelled' | 'expired' | 'dispense-failed' | 'dispense-stuck'; product: KioskProduct; order: KioskOrder }

/** At most one catalog read per 2 s from announced changes (the key's rate limit is shared with the order polling). */
const LIVE_CATALOG_GAP_MS = 2000
type PaymentProblem = '' | 'provider' | 'network' | 'conflict' | 'busy'
/** A 429 (backend #78 per-key limits): the action stays disabled until Retry-After has passed (client clock). */
type Cooldown = { action: 'order' | 'payment' | 'cancel'; until: number }

const isAuthError = (error: unknown) => error instanceof ApiError && (error.status === 401 || error.status === 403)
const RETURN_MS = (screen: Screen, holdForReport = false) => screen.kind === 'paid' ? (holdForReport ? PAID_REPORT_HOLD_MS : PAID_RETURN_MS) : screen.kind === 'ended' ? (screen.reason === 'dispense-failed' || screen.reason === 'dispense-stuck' ? DISPENSE_FAILED_RETURN_MS : ENDED_RETURN_MS) : 0
const RETRYING: MachineState[] = ['offline', 'busy', 'paused', 'sold-out', 'maintenance', 'inactive']
/** Screens from which the hidden gesture opens the setup screen: never while a customer's order is on screen. */
const SETTINGS_FROM: Screen['kind'][] = ['booting', 'service', 'catalog']

export default function PurchasePage() {
  const storage = useMemo(deviceStorage, [])
  // The paired key stored on this tablet first; VITE_KIOSK_API_KEY only as a dev fallback (configuredKioskKey). Never rendered or logged.
  const [key, setKey] = useState(() => resolveKioskKey(storage, configuredKioskKey()).key)
  const api = useMemo(() => createKioskApi(key), [key])
  /** Bumped to run the start-up sequence again (after pairing). */
  const [boot, setBoot] = useState(0)
  const incident = useMemo(() => incidentReportConfig(env, new URLSearchParams(window.location.search).get('incident')), [])
  const [screen, setScreenState] = useState<Screen>(() => (key ? { kind: 'booting' } : { kind: 'setup', mode: 'pair', reason: 'none' }))
  const screenRef = useRef(screen)
  /** When the current screen kind was entered (client clock): drives the slow-dispense notice and the auto return. */
  const enteredAt = useRef(Date.now())
  const setScreen = useCallback((next: Screen) => {
    const previous = screenRef.current
    if (next.kind !== previous.kind || (next.kind === 'setup' && previous.kind === 'setup' && next.mode !== previous.mode)) enteredAt.current = Date.now()
    screenRef.current = next; setScreenState(next)
  }, [])
  const [machine, setMachine] = useState<KioskIdentity | null>(null)
  const machineRef = useRef<KioskIdentity | null>(null)
  const [products, setProductsState] = useState<KioskProduct[]>([])
  const productsRef = useRef<KioskProduct[]>([])
  const setProducts = useCallback((list: KioskProduct[]) => { productsRef.current = list; setProductsState(list) }, [])
  const [checkedAt, setCheckedAt] = useState<string | null>(null)
  const [notice, setNotice] = useState('')
  const [paymentProblem, setPaymentProblem] = useState<PaymentProblem>('')
  const [creatingPayment, setCreatingPayment] = useState(false)
  const [reconnecting, setReconnecting] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [dialog, setDialog] = useState<'help' | 'cancel' | 'incident' | 'order-incident' | 'unpair' | null>(null)
  const [cooldown, setCooldownState] = useState<Cooldown | null>(null)
  const cooldownRef = useRef<Cooldown | null>(null)
  const startCooldown = useCallback((action: Cooldown['action'], error: unknown) => {
    const next = { action, until: Date.now() + retryAfterMs(error) }
    cooldownRef.current = next; setCooldownState(next)
    return next
  }, [])
  const coolingDown = (action: Cooldown['action']) => cooldownRef.current?.action === action && cooldownRef.current.until > Date.now()
  /** Retry-After of the last 429 on a read, so the retry loop of the "busy" state waits at least that long. */
  const busyRetryMs = useRef(0)
  const [unpairing, setUnpairing] = useState(false)
  const [unpairProblem, setUnpairProblem] = useState('')
  /** Key of a pairing just made, used once the technician (or the timer) leaves the "paired" screen. */
  const pairedKey = useRef('')
  const [clock, setClock] = useState(() => Date.now())
  const offset = useRef(0)
  const lastInteraction = useRef(Date.now())
  const [page, setPage] = useState(0)
  const swipe = useRef<{ x: number; y: number; id: number } | null>(null)
  const suppressClick = useRef(false)
  const modal = useRef<HTMLDialogElement>(null)
  const heading = useRef<HTMLHeadingElement>(null)

  const serverNow = () => Date.now() + offset.current
  const remember = (serverTime: number | undefined) => { offset.current = clockOffset(serverTime, Date.now()) }
  const rememberMachine = useCallback((identity: KioskIdentity | null) => { machineRef.current = identity; setMachine(identity) }, [])

  /** The key is missing or refused (401/403): the technician has to pair the tablet (again). */
  const toSetup = useCallback((reason: SetupReason) => {
    setDialog(null)
    setScreen({ kind: 'setup', mode: 'pair', reason })
  }, [setScreen])

  const loadCatalog = useCallback(async () => {
    try {
      const result = await api.catalog()
      remember(result.serverTime)
      setCheckedAt(new Date().toISOString())
      const list = result.data.products ?? []
      setProducts(list)
      let identity = machineRef.current
      // A refusal is explained by the machine status, which may have changed since start-up (for example MAINTENANCE).
      if (result.data.acceptingOrders === false) {
        try { const me = await api.me(); identity = me.data; rememberMachine(me.data) } catch { /* keep the last known status */ }
      }
      const state = machineStateOf(identity?.machineStatus, result.data.acceptingOrders, list.length, result.data.reason)
      if (['booting', 'service', 'catalog'].includes(screenRef.current.kind)) setScreen(state ? { kind: 'service', state } : { kind: 'catalog' })
    } catch (error) {
      setCheckedAt(new Date().toISOString())
      if (isAuthError(error)) toSetup('rejected')
      else if (isRateLimited(error)) {
        // Too many reads with this key: a catalog on screen stays; otherwise wait (at least Retry-After) and try again.
        busyRetryMs.current = retryAfterMs(error)
        if (['booting', 'service'].includes(screenRef.current.kind)) setScreen({ kind: 'service', state: 'busy' })
      } else if (['booting', 'service', 'catalog'].includes(screenRef.current.kind)) setScreen({ kind: 'service', state: 'offline' })
    }
  }, [api, rememberMachine, setProducts, setScreen, toSetup])

  const goHome = useCallback(() => {
    setDialog(null); setPaymentProblem(''); setCreatingPayment(false); setReconnecting(false); setPage(0)
    setScreen({ kind: 'catalog' })
    void loadCatalog()
  }, [loadCatalog, setScreen])

  /** Maps a polled/returned order onto a screen. The backend is the only source of payment state. */
  const applyOrder = useCallback((product: KioskProduct, order: KioskOrder) => {
    const view = viewForOrder(order, serverNow())
    if (view.kind === 'dispensing') { setDialog(current => (current === 'cancel' ? null : current)); setScreen({ kind: 'dispensing', product, order, phase: view.phase }); return }
    if (view.kind === 'paid') { setScreen({ kind: 'paid', product, order }); return }
    if (view.kind === 'dispense-failed') { setScreen({ kind: 'ended', reason: 'dispense-failed', product, order }); return }
    if (view.kind === 'cancelled' || view.kind === 'ended') { setDialog(current => (current === 'cancel' ? null : current)); setScreen({ kind: 'ended', reason: view.kind === 'cancelled' ? 'cancelled' : 'expired', product, order }); return }
    if (view.kind === 'qr') setPaymentProblem('')
    setScreen({ kind: 'order', product, order, view })
  }, [setScreen])

  /**
   * Opens an order the machine already holds (after a reload, or named by a 409 KIOSK_ORDER_IN_PROGRESS): the payment
   * screen with its current payment and countdown, or the dispensing screen. The catalog is read for the product card.
   */
  const openOrder = useCallback(async (order: KioskOrder) => {
    let list = productsRef.current
    const productId = order.items?.[0]?.productId
    if (productId && !list.some(product => product.productId === productId)) {
      try { const catalog = await api.catalog(); list = catalog.data.products ?? []; setProducts(list) } catch { /* the order line is enough */ }
    }
    lastInteraction.current = Date.now()
    setPaymentProblem('')
    applyOrder(productFromOrder(order, list), order)
  }, [api, applyOrder, setProducts])

  /** After /kiosk/me: resume the machine's open order (GET /kiosk/orders/current), else show the catalog. */
  const startSelling = useCallback(async () => {
    try {
      const result = await api.currentOrder()
      remember(result.serverTime)
      if (isResumable(result.data) && ['booting', 'service'].includes(screenRef.current.kind)) { await openOrder(result.data); return }
    } catch (error) {
      if (isAuthError(error)) { toSetup('rejected'); return }
      // 429 or no connection: go on to the catalog; creating an order still answers 409 for an open one, which is resumed then.
    }
    await loadCatalog()
  }, [api, loadCatalog, openOrder, toSetup])

  const refreshOrder = useCallback(async (product: KioskProduct, orderId: string) => {
    const result = await api.getOrder(orderId)
    remember(result.serverTime)
    if (screenRef.current.kind === 'order' || screenRef.current.kind === 'creating') applyOrder(product, result.data)
  }, [api, applyOrder])

  const createPayment = useCallback(async (product: KioskProduct, order: KioskOrder) => {
    if (!order.id) return
    setCreatingPayment(true); setPaymentProblem('')
    try {
      const result = await api.createPayment(order.id)
      remember(result.serverTime)
      // 201 new attempt or 200 reused attempt: both carry the QR to show.
      if (screenRef.current.kind === 'order') applyOrder(product, { ...order, currentPayment: result.data })
    } catch (error) {
      if (isAuthError(error)) { toSetup('rejected'); return }
      if (isRateLimited(error)) { startCooldown('payment', error); setPaymentProblem('busy'); return }
      if (error instanceof ApiError && error.status === 502) setPaymentProblem('provider')
      else if (error instanceof ApiError && (error.status === 409 || error.status === 404)) {
        // Not payable / attempt in flight / limit reached: the order state decides what to show next.
        setPaymentProblem('conflict')
        try { await refreshOrder(product, order.id) } catch { /* polling keeps trying */ }
      } else setPaymentProblem('network')
    } finally { setCreatingPayment(false) }
  }, [api, applyOrder, refreshOrder, startCooldown, toSetup])

  /** The order named by a 409 KIOSK_ORDER_IN_PROGRESS (or the machine's current one): true when it is on screen now. */
  async function resumeOpenOrder(orderId: string | undefined): Promise<boolean> {
    const read = async () => {
      if (orderId) { try { return await api.getOrder(orderId) } catch { /* fall back to the current order */ } }
      return api.currentOrder()
    }
    try {
      const result = await read()
      remember(result.serverTime)
      if (!isResumable(result.data)) return false
      setNotice('Máy đang có một đơn chờ thanh toán nên mở lại đơn đó. Bạn có thể thanh toán tiếp hoặc hủy đơn để chọn lại.')
      await openOrder(result.data)
      return true
    } catch { return false }
  }

  async function selectProduct(product: KioskProduct) {
    if (screenRef.current.kind !== 'catalog' || !product.productId || coolingDown('order')) return
    setNotice(''); setPaymentProblem(''); setScreen({ kind: 'creating', product })
    try {
      const result = await api.createOrder(product.productId)
      remember(result.serverTime)
      lastInteraction.current = Date.now()
      applyOrder(product, result.data)
    } catch (error) {
      if (isAuthError(error)) { toSetup('rejected'); return }
      // Backend #78: one unpaid order per machine. The open one (left by a reload or a double tap) is shown instead of an error.
      const inProgress = orderInProgress(error)
      if (inProgress && await resumeOpenOrder(inProgress.orderId)) return
      // BE #151: the machine went offline (or stopped selling) since the catalog was read: no order, no box held.
      const refused = refusedMachineState(error)
      if (refused) { setScreen({ kind: 'service', state: refused }); return }
      if (isRateLimited(error)) {
        startCooldown('order', error)
        setScreen({ kind: 'catalog' })
        return
      }
      // Never retried automatically: after a timeout the order may already exist and hold a box; it expires by itself.
      setNotice(inProgress
        ? 'Máy đang có một đơn khác chờ thanh toán. Vui lòng chờ ít phút để đơn đó tự hết hạn rồi chọn lại. Bạn chưa bị trừ tiền.'
        : error instanceof ApiError && (error.status === 409 || error.status === 404)
          ? 'Sản phẩm này vừa hết. Vui lòng chọn sản phẩm khác. Bạn chưa bị trừ tiền.'
          : 'Chưa tạo được đơn hàng do lỗi kết nối. Bạn chưa bị trừ tiền, vui lòng chọn lại sau giây lát.')
      setScreen({ kind: 'catalog' })
      void loadCatalog()
    }
  }

  async function cancelOrder(automatic = false) {
    const current = screenRef.current
    if (current.kind !== 'order' || !current.order.id || cancelling || coolingDown('cancel')) return
    setCancelling(true)
    try {
      const result = await api.cancelOrder(current.order.id)
      setDialog(null)
      // Usually CANCELLED; an order already released by the reservation sweep reads as expired, a paid one as paid.
      const view = viewForOrder(result.data, serverNow())
      if (view.kind === 'cancelled') setScreen({ kind: 'ended', reason: 'cancelled', product: current.product, order: result.data })
      else applyOrder(current.product, result.data)
    } catch (error) {
      if (isAuthError(error)) toSetup('rejected')
      else if (isRateLimited(error)) {
        const wait = startCooldown('cancel', error)
        if (!automatic) setNotice(`Hệ thống đang bận nên chưa hủy được đơn. Vui lòng thử lại sau ${waitSecondsLeft(wait.until, Date.now())} giây; đơn chưa thanh toán sẽ tự hủy khi hết giờ.`)
      } else if (error instanceof ApiError && error.status === 409) {
        // Paid just in time: show what the backend says instead of cancelling.
        try { await refreshOrder(current.product, current.order.id) } catch { /* polling continues */ }
      } else if (!automatic) setNotice('Chưa hủy được đơn do lỗi kết nối. Vui lòng thử lại; đơn chưa thanh toán sẽ tự hủy khi hết giờ.')
    } finally { setCancelling(false); setDialog(current => (current === 'cancel' ? null : current)) }
  }

  // ---- pairing and the technician's setup screen (backend #78)

  /** A pairing succeeded: keep the key on the device, show which machine it is, then start selling. */
  const onPaired = useCallback(async (newKey: string) => {
    const saved = storeKioskKey(storage, newKey)
    pairedKey.current = newKey
    let identity: KioskIdentity | null = null
    try { const me = await createKioskApi(newKey).me(); remember(me.serverTime); identity = me.data } catch { /* checked again when selling starts */ }
    rememberMachine(identity)
    setScreen({ kind: 'setup', mode: 'paired', identity, saved })
  }, [rememberMachine, setScreen, storage])

  const startAfterPairing = useCallback(() => {
    const next = pairedKey.current
    pairedKey.current = ''
    if (!next) return
    setProducts([])
    setScreen({ kind: 'booting' })
    setKey(next)
    setBoot(value => value + 1)
  }, [setProducts, setScreen])

  /** Hidden gesture (hold the logo 5 s, tap it 5 times, or Ctrl+Alt+K): the technician's setup screen. Never during an order. */
  const openSettings = useCallback(() => {
    if (!key || !SETTINGS_FROM.includes(screenRef.current.kind)) return
    setDialog(null)
    setScreen({ kind: 'setup', mode: 'settings' })
    api.me().then(result => rememberMachine(result.data), error => { if (isAuthError(error)) toSetup('rejected') })
  }, [api, key, rememberMachine, setScreen, toSetup])

  const leaveSettings = useCallback(() => {
    if (machineRef.current) { goHome(); return }
    setScreen({ kind: 'booting' }); setBoot(value => value + 1)
  }, [goHome, setScreen])

  async function unpair() {
    if (unpairing) return
    setUnpairing(true); setUnpairProblem('')
    try { await api.unpair() } catch (error) {
      // 401: the key is already revoked, which is what unpairing wants; anything else leaves the key in force.
      if (!isAuthError(error)) {
        setUnpairProblem(isRateLimited(error)
          ? `Hệ thống đang bận. Vui lòng thử lại sau ${Math.ceil(retryAfterMs(error) / 1000)} giây.`
          : 'Chưa bỏ ghép được do lỗi kết nối. Khóa của máy vẫn còn hiệu lực; vui lòng thử lại.')
        setUnpairing(false)
        return
      }
    }
    forgetKioskKey(storage)
    rememberMachine(null); setProducts([]); setUnpairing(false)
    setKey('')
    toSetup('unpaired')
  }

  const holdTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  const tapCounter = useMemo(() => createTapCounter(), [])
  const stopHold = () => { clearTimeout(holdTimer.current); holdTimer.current = undefined }
  useEffect(() => () => clearTimeout(holdTimer.current), [])
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.ctrlKey && event.altKey && event.key.toLowerCase() === 'k') { event.preventDefault(); openSettings() } }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [openSettings])

  // Startup: verify the key (GET /kiosk/me), resume an open order, else load the catalog. Without a key: the setup screen.
  useEffect(() => {
    if (!key) return
    let active = true
    api.me().then(result => { if (active) { remember(result.serverTime); rememberMachine(result.data); void startSelling() } },
      error => {
        if (!active) return
        setCheckedAt(new Date().toISOString())
        if (isAuthError(error)) toSetup('rejected')
        else if (isRateLimited(error)) { busyRetryMs.current = retryAfterMs(error); setScreen({ kind: 'service', state: 'busy' }) }
        else setScreen({ kind: 'service', state: 'offline' })
      })
    return () => { active = false }
  }, [api, key, boot, startSelling, rememberMachine, setScreen, toSetup])

  // Catalog refresh while idle; retry while offline / busy / paused / sold out. A refused key goes to the setup screen instead.
  const retrying = screen.kind === 'catalog' || (screen.kind === 'service' && RETRYING.includes(screen.state))
  const serviceState = screen.kind === 'service' ? screen.state : null
  useEffect(() => {
    if (!retrying || !key) return
    const every = screen.kind === 'catalog' ? CATALOG_REFRESH_MS : serviceState === 'busy' ? Math.max(SERVICE_RETRY_MS, busyRetryMs.current) : SERVICE_RETRY_MS
    const timer = setInterval(() => {
      if (!machineRef.current) {
        api.me().then(result => { rememberMachine(result.data); void startSelling() }, error => {
          setCheckedAt(new Date().toISOString())
          if (isAuthError(error)) toSetup('rejected')
        })
      } else void loadCatalog()
    }, every)
    return () => clearInterval(timer)
  }, [retrying, screen.kind, serviceState, key, api, loadCatalog, rememberMachine, startSelling, toSetup])

  // Realtime channel (api-contract/realtime.md §6): the machine's orders and its catalog are told at once. It only makes the
  // polling below run earlier and never replaces it, so a kiosk without the channel works as before.
  const pollOrderNow = useRef<(changedId?: string) => void>(() => {})
  useEffect(() => {
    const url = key ? configuredRealtimeAddress() : ''
    if (!url) return
    const catalog = createLiveTrigger({
      run: async () => { if (machineRef.current && ['service', 'catalog'].includes(screenRef.current.kind)) await loadCatalog(); return true },
      gapMs: () => LIVE_CATALOG_GAP_MS,
    })
    const connection = createRealtime({
      url,
      credential: async () => ({ kioskKey: key }),
      onReady: () => { catalog.poke(); pollOrderNow.current() },
      onChange: change => { if (change.topic === 'CATALOG') catalog.poke(); else if (change.topic === 'ORDER') pollOrderNow.current(change.id) },
      onRefused: async () => {
        try { await api.me(); return true } catch (error) {
          if (!isAuthError(error)) return true
          toSetup('rejected')
          return false
        }
      },
    })
    const offline = () => connection.disconnect()
    const online = () => connection.authenticate()
    window.addEventListener('offline', offline)
    window.addEventListener('online', online)
    connection.authenticate()
    return () => {
      window.removeEventListener('offline', offline)
      window.removeEventListener('online', online)
      connection.dispose(); catalog.dispose()
    }
  }, [key, api, loadCatalog, toSetup])

  // Automatically create the first payment attempt when the order has none.
  const orderId = screen.kind === 'order' || screen.kind === 'dispensing' ? screen.order.id : undefined
  const polling = screen.kind === 'order' || screen.kind === 'dispensing'
  const needsPayment = screen.kind === 'order' && screen.view.kind === 'create-payment'
  useEffect(() => {
    const current = screenRef.current
    if (!needsPayment || creatingPayment || paymentProblem || current.kind !== 'order') return
    void createPayment(current.product, current.order)
  }, [needsPayment, orderId, creatingPayment, paymentProblem, createPayment])

  // Status polling: every 2.5 s, backing off to 10 s on network errors and to Retry-After on a 429; stops on final states
  // or leaving the screen. It continues while the machine dispenses: the backend reports DISPENSING, then COMPLETED or DISPENSE_FAILED.
  useEffect(() => {
    if ((screen.kind !== 'order' && screen.kind !== 'dispensing') || !orderId) return
    const product = screen.product
    let failures = 0, timer: ReturnType<typeof setTimeout>, stopped = false, reading = false, again = false, resumeAt = 0
    const controller = new AbortController()
    const tick = async () => {
      let wait: number | undefined
      reading = true; again = false
      try {
        const result = await api.getOrder(orderId, controller.signal)
        if (stopped) return
        remember(result.serverTime)
        failures = 0; setReconnecting(false)
        // A response that lands after the customer cancelled (or the order ended) must not bring the old screen back.
        if (screenRef.current.kind !== 'order' && screenRef.current.kind !== 'dispensing') return
        applyOrder(product, result.data)
      } catch (error) {
        if (stopped) return
        if (isAuthError(error)) { toSetup('rejected'); return }
        if (error instanceof ApiError && error.status === 404) { goHome(); return }
        failures += 1; setReconnecting(true)
        if (isRateLimited(error)) { wait = retryAfterMs(error); resumeAt = Date.now() + wait }
      } finally { reading = false }
      if (!stopped && (screenRef.current.kind === 'order' || screenRef.current.kind === 'dispensing')) timer = setTimeout(tick, again && !failures ? 0 : nextPollDelay(failures, wait))
    }
    timer = setTimeout(tick, nextPollDelay(0))
    // Told that this order changed: read it now, or right after the read under way (never during a Retry-After).
    pollOrderNow.current = changedId => {
      if (stopped || (changedId && changedId !== orderId) || Date.now() < resumeAt) return
      if (reading) { again = true; return }
      clearTimeout(timer); void tick()
    }
    return () => { stopped = true; pollOrderNow.current = () => {}; controller.abort(); clearTimeout(timer) }
    // Restart only when the order changes, not on every poll result.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [orderId, polling])

  // Clock for countdowns, the idle timeout, the slow-dispense notice, the automatic returns and Retry-After waits.
  const pairedShown = screen.kind === 'setup' && screen.mode === 'paired'
  const ticking = ['creating', 'order', 'dispensing', 'paid', 'ended'].includes(screen.kind) || pairedShown || !!cooldown
  useEffect(() => {
    if (!ticking) return
    setClock(Date.now())
    const timer = setInterval(() => setClock(Date.now()), 500)
    return () => clearInterval(timer)
  }, [ticking])
  useEffect(() => {
    if (cooldown && clock >= cooldown.until) { cooldownRef.current = null; setCooldownState(null) }
  }, [clock, cooldown])
  const waitLeft = (action: Cooldown['action']) => (cooldown?.action === action ? waitSecondsLeft(cooldown.until, clock) : 0)
  useEffect(() => {
    if (screen.kind !== 'order') return
    const touch = () => { lastInteraction.current = Date.now() }
    window.addEventListener('pointerdown', touch)
    window.addEventListener('keydown', touch)
    return () => { window.removeEventListener('pointerdown', touch); window.removeEventListener('keydown', touch) }
  }, [screen.kind])
  useEffect(() => {
    // While a live QR is shown the customer is paying on their phone and does not touch the kiosk: the reservation
    // deadline (countdown) ends that order, not the idle timer, so an untouched screen never cancels mid-transfer.
    if (screen.kind === 'order' && screen.view.kind !== 'qr' && clock - lastInteraction.current > IDLE_SECONDS * 1000) {
      lastInteraction.current = Date.now()
      void cancelOrder(true)
    }
  })

  // Reservation deadline passed but the server still says PENDING_PAYMENT (its expiry sweep runs every ~30 s): do not
  // stay on "Đang kiểm tra kết quả thanh toán…" forever. A few seconds after the deadline, cancel the order ourselves;
  // cancelOrder shows the expired/cancelled screen, which returns to the catalog by itself (a late payment still wins).
  const expiryHandled = useRef<string | null>(null)
  useEffect(() => {
    if (screen.kind !== 'order' || !screen.order.id || !screen.order.expiresAt) return
    if (expiryHandled.current === screen.order.id) return
    if (serverNow() - Date.parse(screen.order.expiresAt) < EXPIRY_GRACE_MS) return
    expiryHandled.current = screen.order.id
    void cancelOrder(true)
  })

  // No result from the machine for too long (lost MQTT, no report): stop waiting, keep the order code on screen.
  useEffect(() => {
    if (screen.kind === 'dispensing' && clock - enteredAt.current >= DISPENSE_STUCK_MS) setScreen({ kind: 'ended', reason: 'dispense-stuck', product: screen.product, order: screen.order })
  }, [clock, screen, setScreen])

  // Final screens return to the catalog by themselves; the time left is shown on screen.
  const returnMs = RETURN_MS(screen, incident.enabled)
  const returnLeft = returnMs ? Math.min(returnMs / 1000, Math.max(0, Math.ceil((enteredAt.current + returnMs - clock) / 1000))) : 0
  useEffect(() => {
    if (returnMs && clock - enteredAt.current >= returnMs) goHome()
  }, [clock, returnMs, goHome])
  // The "paired" confirmation starts selling by itself after a few seconds.
  const pairedLeft = pairedShown ? Math.min(PAIRED_CONTINUE_MS / 1000, Math.max(0, Math.ceil((enteredAt.current + PAIRED_CONTINUE_MS - clock) / 1000))) : 0
  useEffect(() => {
    if (pairedShown && clock - enteredAt.current >= PAIRED_CONTINUE_MS) startAfterPairing()
  }, [clock, pairedShown, startAfterPairing])

  useEffect(() => {
    if (!notice) return
    const timer = setTimeout(() => setNotice(''), 10_000)
    return () => clearTimeout(timer)
  }, [notice])

  const setupMode = screen.kind === 'setup' ? screen.mode : ''
  useEffect(() => { heading.current?.focus(); window.scrollTo(0, 0) }, [screen.kind, setupMode])
  useEffect(() => { if (dialog) { if (!modal.current?.open) modal.current?.showModal() } else modal.current?.close() }, [dialog])

  // Catalog paging: 2 products per page, auto-advance every 30 s.
  const pageCount = Math.max(1, Math.ceil(products.length / 2))
  const currentPage = Math.min(page, pageCount - 1)
  const changePage = (delta: number) => setPage(Math.max(0, Math.min(pageCount - 1, currentPage + delta)))
  useEffect(() => {
    if (screen.kind !== 'catalog' || dialog || pageCount < 2) return
    const timer = setTimeout(() => setPage((currentPage + 1) % pageCount), 30_000)
    return () => clearTimeout(timer)
  }, [screen.kind, dialog, currentPage, pageCount])

  // Backend #80: the big catalog card uses the full image (thumbnail as a stand-in), the small one beside the QR the 400 px
  // thumbnail; without either, or when it fails to load, the neutral drawing.
  const imageOf = (product: KioskProduct) => productImage(product.imageUrl || product.thumbnailUrl, placeholderImage)
  const thumbOf = (product: KioskProduct) => productImage(product.thumbnailUrl || product.imageUrl, placeholderImage)
  const orderCode = 'order' in screen ? screen.order.orderCode : undefined
  const slowDispense = screen.kind === 'dispensing' && clock - enteredAt.current >= DISPENSE_SLOW_MS
  // K-07 (FE 8.3): after a paid order the machine did not serve, the incident QR also carries the order code.
  const failedOrderCode = screen.kind === 'ended' && (screen.reason === 'dispense-failed' || screen.reason === 'dispense-stuck') ? screen.order.orderCode : undefined
  // Đợt 3 (ĐX-6/7): Form 1 "Sự cố đơn hàng" from the screens after payment (dispensing, served, failed): the order's own link.
  const reportOrder = screen.kind === 'dispensing' || screen.kind === 'paid' || failedOrderCode ? ('order' in screen ? screen.order : undefined) : undefined
  const orderIssue = incident.enabled && reportOrder?.id
    ? <button className="buy-incident buy-incident-inline buy-incident-order" onClick={() => setDialog('order-incident')}><span aria-hidden="true">!</span> Có vấn đề với đơn hàng?</button>
    : null
  const orderWait = waitLeft('order')
  const cancelWait = waitLeft('cancel')

  return <div className="buy-app buy-screen">
    <header className="buy-header">
      {/* Hidden technician gesture (backend #78 setup): hold the logo 5 s or tap it 5 times. Not a control for customers. */}
      <div className="buy-brand" onContextMenu={event => event.preventDefault()} onPointerUp={stopHold} onPointerLeave={stopHold} onPointerCancel={stopHold}
        onPointerDown={() => { stopHold(); if (tapCounter(Date.now())) { openSettings(); return } holdTimer.current = setTimeout(openSettings, HOLD_TO_OPEN_MS) }}>
        <BrandLogo on="light" className="buy-logo" />
      </div>
      {machine && <div className="buy-machine"><strong>Máy {machine.machineCode}</strong><span>{machine.machineName}</span></div>}
      <button className="buy-help" onClick={() => setDialog('help')}>Trợ giúp</button>
    </header>
    <main className="buy-main">
      {notice && <p role="alert" className="buy-error">{notice}</p>}

      {screen.kind === 'booting' && <StateScreen heading={heading} spinner title="Đang khởi động máy" text="Máy đang kết nối với hệ thống bán hàng." next="Vui lòng chờ trong giây lát." />}
      {screen.kind === 'service' && <StateScreen heading={heading} tone={screen.state === 'sold-out' ? 'calm' : 'warn'} spinner={screen.state === 'offline'} {...MACHINE_STATE_COPY[screen.state]}
        foot={<>{machine && <span>Máy {machine.machineCode}</span>}{screen.state !== 'unconfigured' && checkedAt && <span>Kiểm tra lần cuối {formatDateTime(checkedAt)}</span>}</>} />}

      {screen.kind === 'setup' && screen.mode === 'pair' && <PairingScreen heading={heading} reason={screen.reason} onPaired={onPaired}
        onCancel={screen.reason === 'repair' ? () => setScreen({ kind: 'setup', mode: 'settings' }) : undefined} />}
      {screen.kind === 'setup' && screen.mode === 'settings' && <SettingsScreen heading={heading} machine={machine} onClose={leaveSettings}
        onRepair={() => setScreen({ kind: 'setup', mode: 'pair', reason: 'repair' })} onUnpair={() => { setUnpairProblem(''); setDialog('unpair') }} />}
      {screen.kind === 'setup' && screen.mode === 'paired' && <PairedScreen heading={heading} identity={screen.identity} saved={screen.saved} secondsLeft={pairedLeft} onContinue={startAfterPairing} />}

      {screen.kind === 'catalog' && <>
        <section className="buy-catalog-title"><h1 ref={heading} tabIndex={-1}>Chạm để chọn sản phẩm</h1><p>Mỗi đơn gồm 1 hộp. Giá trên thẻ là giá bạn thanh toán; mã QR hiện ngay sau khi chọn.</p></section>
        {/* 429 on POST /kiosk/orders (10 per minute per key): the cards stay disabled until Retry-After has passed. */}
        {orderWait > 0 && <p role="alert" className="buy-error buy-wait-note">Máy đang nhận quá nhiều đơn trong một phút. Bạn chưa bị trừ tiền. Vui lòng chờ <span aria-hidden="true">{orderWait} giây</span><span className="sr-only">ít giây</span> rồi chọn lại.</p>}
        <div className="buy-products" key={currentPage} role="region" aria-label="Danh sách sản phẩm, vuốt trái hoặc phải để chuyển trang" tabIndex={0}
          onKeyDown={event => { suppressClick.current = false; if (event.key === 'ArrowRight') { event.preventDefault(); changePage(1) } if (event.key === 'ArrowLeft') { event.preventDefault(); changePage(-1) } }}
          onPointerDown={event => { if (event.button !== 0) return; suppressClick.current = false; swipe.current = { x: event.clientX, y: event.clientY, id: event.pointerId } }}
          onPointerMove={event => { const start = swipe.current; if (start && Math.abs(event.clientX - start.x) > 12) { suppressClick.current = true; event.currentTarget.setPointerCapture(event.pointerId) } }}
          onPointerUp={event => { const start = swipe.current; swipe.current = null; if (!start || start.id !== event.pointerId) return; const dx = event.clientX - start.x, dy = event.clientY - start.y; if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.3) { suppressClick.current = true; changePage(dx < 0 ? 1 : -1) } }}
          onPointerCancel={() => { swipe.current = null }}
          onClickCapture={event => { if (suppressClick.current) { event.preventDefault(); event.stopPropagation(); suppressClick.current = false } }}>
          {products.slice(currentPage * 2, currentPage * 2 + 2).map(product => {
            const low = (product.availableQuantity ?? 0) <= 2
            // Server price of the box that would be sold now; a near-expiry box shows its original price struck and the % off (FE 7.5).
            const price = priceView({ price: product.price, originalPrice: product.originalPrice, discountPercent: product.discountPercent })
            return <button className="buy-product" key={product.productId} disabled={orderWait > 0} onClick={() => void selectProduct(product)}>
              <div className="buy-product-top"><span>1 hộp</span>{price.discounted && <span className="buy-discount-tag">{price.tag}<span className="sr-only"> {discountReasonText(product.discountReason).toLowerCase()}</span></span>}<small data-low={low || undefined}>{low ? 'Còn ít' : 'Còn hàng'}</small></div>
              <img src={imageOf(product)} alt="" draggable={false} decoding="async" onError={showPlaceholder} />
              <div className="buy-product-info"><span className="buy-product-name">{product.name}</span><p>{product.description || 'Trái cây tươi'}</p><div><span className="buy-price"><strong>{price.current}</strong>{price.discounted && <s><span className="sr-only">Giá gốc </span>{price.original}</s>}</span><span className="buy-product-cta">Chạm để mua <Icon name="arrow" /></span></div></div>
            </button>
          })}
        </div>
        {pageCount > 1 && <nav className="buy-pager" aria-label="Trang sản phẩm">
          <button aria-label="Trang sản phẩm trước" disabled={currentPage === 0} onClick={() => changePage(-1)}>←</button>
          <div><span role="status">Trang {currentPage + 1} / {pageCount}</span><small>Vuốt trái / phải · Tự chuyển sau 30 giây</small></div>
          <button aria-label="Trang sản phẩm sau" disabled={currentPage === pageCount - 1} onClick={() => changePage(1)}>→</button>
        </nav>}
      </>}

      {(screen.kind === 'creating' || screen.kind === 'order') && <section className="buy-pay" aria-label="Thanh toán đơn hàng">
        <div className="buy-pay-side">
          <div className="buy-pay-product">
            <img src={thumbOf(screen.product)} alt="" decoding="async" onError={showPlaceholder} />
            <div><p className="buy-kicker">Bạn đã chọn</p><h1 ref={heading} tabIndex={-1}>{screen.product.name}</h1><p className="buy-pay-qty">1 hộp</p></div>
          </div>
          <dl className="buy-pay-total">
            {/* Amount is always the server's order total; the kiosk never computes prices. */}
            <dt>Số tiền thanh toán</dt><dd>{screen.kind === 'order' ? money(screen.order.totalAmount) : '…'}</dd>
          </dl>
          {screen.kind === 'order' && <OrderDiscount order={screen.order} />}
          <Countdown screen={screen} serverNow={clock + offset.current} />
          <button className="buy-cancel" disabled={screen.kind === 'creating' || cancelling || cancelWait > 0} onClick={() => setDialog('cancel')}>{cancelWait > 0 ? `Hủy đơn (thử lại sau ${cancelWait} giây)` : 'Hủy đơn và chọn lại'}</button>
          {screen.kind === 'order' && screen.order.orderCode && <p className="buy-pay-code">Mã đơn <strong>{screen.order.orderCode}</strong></p>}
        </div>
        <div className="buy-pay-qr">
          <h2>Quét mã VietQR để thanh toán</h2>
          <p>Mở ứng dụng ngân hàng trên điện thoại và quét mã. Máy tự xác nhận khi nhận được tiền.</p>
          <PaymentPanel screen={screen} problem={paymentProblem} creating={creatingPayment} reconnecting={reconnecting} serverNow={clock + offset.current} waitLeft={waitLeft('payment')}
            onRenew={() => { if (screen.kind === 'order') void createPayment(screen.product, screen.order) }} />
        </div>
      </section>}

      {screen.kind === 'dispensing' && <section className="buy-result buy-result-success" aria-labelledby="buy-result-title">
        <div className="buy-result-icon" aria-hidden="true"><span className="buy-spinner" /></div>
        <p className="buy-kicker">Đã nhận thanh toán {money(screen.order.totalAmount)}</p>
        <h1 id="buy-result-title" ref={heading} tabIndex={-1}>{screen.phase === 'sending' ? 'Đang gửi lệnh nhả hàng' : 'Máy đang nhả hàng'}</h1>
        <div role="status" className="buy-result-description">
          <p>{screen.phase === 'sending' ? `Máy đang chuẩn bị nhả 1 hộp ${screen.product.name?.toLowerCase() ?? ''}.` : 'Hộp trái cây sẽ rơi xuống khay bên dưới.'} Vui lòng chờ, không rời máy và không thanh toán lại.</p>
          {reconnecting && <p className="buy-reconnect">Đang kết nối lại với hệ thống… Đơn của bạn đã được thanh toán.</p>}
        </div>
        {slowDispense && <div className="buy-slow" role="alert"><strong>Máy đang xử lý lâu hơn bình thường.</strong> Bạn đã thanh toán, không cần thanh toán lại. Nếu chưa nhận được hộp sau 2 phút, vui lòng báo nhân viên mã đơn bên dưới.</div>}
        <OrderCode code={screen.order.orderCode} large={slowDispense} />
        {orderIssue && <div className="buy-result-actions">{orderIssue}</div>}
      </section>}

      {screen.kind === 'paid' && <section className="buy-result buy-result-success" aria-labelledby="buy-result-title">
        <div className="buy-result-icon" aria-hidden="true"><Icon name="bag" /></div>
        <p className="buy-kicker">Cảm ơn bạn đã chọn FreshVend</p>
        <h1 id="buy-result-title" ref={heading} tabIndex={-1}>Mời bạn lấy trái cây</h1>
        <div role="status" className="buy-result-description"><p>Hộp <strong>{screen.product.name?.toLowerCase()}</strong> đã ở khay bên dưới. Chúc bạn ngon miệng!</p></div>
        <OrderCode code={screen.order.orderCode} />
        <div className="buy-result-actions">
          <div className="buy-result-actions-row">{orderIssue}<button className="buy-primary" onClick={goHome}>Mua sản phẩm khác <Icon name="arrow" /></button></div>
          <small>Tự về màn hình chính sau {returnLeft} giây</small>
        </div>
      </section>}

      {screen.kind === 'ended' && (screen.reason === 'dispense-failed' || screen.reason === 'dispense-stuck') && <section className="buy-result buy-result-failed" aria-labelledby="buy-result-title">
        <div className="buy-result-icon" aria-hidden="true"><span>!</span></div>
        <p className="buy-kicker">Đã nhận thanh toán {money(screen.order.totalAmount)}</p>
        <h1 id="buy-result-title" ref={heading} tabIndex={-1}>{screen.reason === 'dispense-stuck' ? 'Máy chưa báo kết quả nhả hàng' : 'Máy chưa nhả được hàng'}</h1>
        <div role="alert" className="buy-result-description"><p>{screen.reason === 'dispense-stuck'
          ? 'Bạn đã thanh toán nhưng máy chưa xác nhận đã nhả hộp. Nếu chưa nhận được hộp trong khay, quét mã QR để báo sự cố: đơn của bạn được điền sẵn. Không thanh toán lại.'
          : 'Bạn đã thanh toán nhưng máy chưa nhả được hộp trái cây. Quét mã QR để báo sự cố và nhận hoàn tiền: đơn của bạn được điền sẵn. Không thanh toán lại.'}</p></div>
        <div className="buy-result-actions">
          <div className="buy-result-actions-row">
            {incident.enabled && <button className="buy-incident buy-incident-inline" onClick={() => setDialog(reportOrder?.id ? 'order-incident' : 'incident')}><span aria-hidden="true">!</span> Quét mã QR báo sự cố</button>}
            <button className="buy-primary" onClick={goHome}>Về màn hình chính</button>
          </div>
          <small>Tự về màn hình chính sau {returnLeft} giây</small>
        </div>
      </section>}

      {screen.kind === 'ended' && (screen.reason === 'cancelled' || screen.reason === 'expired') && <EndedScreen heading={heading} reason={screen.reason} order={screen.order} returnLeft={returnLeft} onHome={goHome} />}
    </main>
    <footer className="buy-footer">{incident.enabled && screen.kind !== 'setup'
      ? <button className="buy-incident" onClick={() => setDialog('incident')}><span aria-hidden="true">!</span> Báo sự cố</button>
      : <span><Icon name="leaf" /> Tươi ngon, gần bạn hơn.</span>}<span>1 hộp / đơn <b>·</b> Thanh toán VietQR</span></footer>
    <dialog className="buy-dialog" ref={modal} onCancel={() => setDialog(null)} onClose={() => setDialog(null)} aria-labelledby="buy-dialog-title">
      <header><h2 id="buy-dialog-title">{dialog === 'cancel' ? 'Hủy đơn hàng?' : dialog === 'incident' ? 'Báo sự cố với máy' : dialog === 'order-incident' ? 'Sự cố với đơn hàng' : dialog === 'unpair' ? 'Bỏ ghép máy này?' : 'Bạn cần hỗ trợ?'}</h2><button aria-label="Đóng" onClick={() => setDialog(null)}><Icon name="close" /></button></header>
      {dialog === 'cancel' && <><p>Bạn chưa bị trừ tiền. Hộp trái cây đang giữ cho bạn sẽ được trả lại. Sau khi hủy, đừng chuyển tiền vào mã QR này.</p>
        <div className="buy-dialog-actions"><button className="buy-primary" onClick={() => setDialog(null)}>Tiếp tục thanh toán</button><button disabled={cancelling} onClick={() => void cancelOrder()}>{cancelling ? 'Đang hủy…' : 'Xác nhận hủy đơn'}</button></div></>}
      {dialog === 'unpair' && <><p>Thiết bị này sẽ ngừng bán hàng ngay. Khóa của máy{machine ? <> <strong>{machine.machineCode}</strong></> : null} trên thiết bị bị thu hồi; muốn bán lại phải tạo mã ghép mới trên trang quản trị.</p>
        {unpairProblem && <p role="alert" className="buy-error">{unpairProblem}</p>}
        <div className="buy-dialog-actions"><button className="buy-primary" onClick={() => setDialog(null)}>Giữ nguyên</button><button disabled={unpairing} onClick={() => void unpair()}>{unpairing ? 'Đang bỏ ghép…' : 'Xác nhận bỏ ghép'}</button></div></>}
      {dialog === 'help' && <><p>Chạm sản phẩm trên màn hình để chọn. Mỗi đơn gồm một hộp. Quét mã VietQR bằng ứng dụng ngân hàng; máy tự xác nhận khi nhận được tiền.</p>
        <h3>Đã thanh toán nhưng màn hình chưa xác nhận?</h3><p>Không thanh toán lại. Chờ thêm ít giây; nếu vẫn chưa xác nhận, hãy báo nhân viên mã đơn và mã máy.</p>
        {orderCode && <p><strong>Mã đơn {orderCode}</strong></p>}
        {machine && <p><strong>Máy {machine.machineCode}</strong> · {machine.machineName}</p>}</>}
      {dialog === 'incident' && <IncidentPanel api={api} machine={machine} />}
      {dialog === 'order-incident' && <IncidentPanel api={api} machine={machine} orderCode={reportOrder?.orderCode} orderId={reportOrder?.id} />}
    </dialog>
  </div>
}

const SETUP_REASON_TEXT: Record<SetupReason, string> = {
  none: 'Máy này chưa được ghép với hệ thống bán hàng. Tạo mã ghép trên trang quản trị (Máy bán hàng → chọn máy → Ghép kiosk) rồi nhập mã dưới đây. Mã dùng một lần và hết hạn sau 10 phút.',
  rejected: 'Khóa đã lưu trên thiết bị không còn hiệu lực (đã bị thu hồi, hoặc máy đã được ghép với thiết bị khác). Tạo mã ghép mới trên trang quản trị rồi nhập dưới đây.',
  unpaired: 'Đã bỏ ghép: thiết bị này không còn bán hàng cho máy nào. Muốn bán lại, tạo mã ghép mới trên trang quản trị rồi nhập dưới đây.',
  repair: 'Nhập mã ghép mới để thay khóa của máy. Khóa đang dùng bị thu hồi ngay khi ghép thành công.',
}

/**
 * Setup screen for technicians (backend #78): one-time pairing code (typed with or without the dash, shown XXXX-XXXX) and
 * an optional device label. 400 → same message for every bad code; 429 → the button waits for Retry-After. The key the
 * backend returns goes straight to `onPaired`: never rendered, never logged.
 */
function PairingScreen({ heading, reason, onPaired, onCancel }: {
  heading: RefObject<HTMLHeadingElement | null>; reason: SetupReason; onPaired: (key: string) => Promise<void>; onCancel?: () => void
}) {
  const [code, setCode] = useState('')
  const [label, setLabel] = useState('')
  const [busy, setBusy] = useState(false)
  const [problem, setProblem] = useState('')
  const [waitUntil, setWaitUntil] = useState(0)
  const [now, setNow] = useState(() => Date.now())
  const codeInput = useRef<HTMLInputElement>(null)
  const left = waitSecondsLeft(waitUntil, now)
  useEffect(() => {
    if (!waitUntil) return
    const timer = setInterval(() => { const at = Date.now(); setNow(at); if (at >= waitUntil) { setWaitUntil(0); clearInterval(timer) } }, 500)
    return () => clearInterval(timer)
  }, [waitUntil])

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (busy || left > 0) return
    if (!isCompletePairingCode(code)) {
      setProblem('Mã ghép gồm 8 ký tự, dạng XXXX-XXXX. Kiểm tra lại mã trên trang quản trị.')
      codeInput.current?.focus()
      return
    }
    setBusy(true); setProblem('')
    try {
      const result = await kioskPairingApi.pair(pairingBody(code, label))
      if (!result?.kioskKey) throw new ApiError(500, 'missing key')
      await onPaired(result.kioskKey)
    } catch (error) {
      if (isRateLimited(error)) {
        const until = Date.now() + retryAfterMs(error)
        setNow(Date.now()); setWaitUntil(until)
        setProblem(`Đã thử ghép quá nhiều lần. Vui lòng chờ ${waitSecondsLeft(until, Date.now())} giây rồi thử lại.`)
      } else {
        setProblem(pairingProblem(error))
        codeInput.current?.focus(); codeInput.current?.select()
      }
      setBusy(false)
    }
  }

  return <section className="buy-result buy-setup" aria-labelledby="buy-setup-title">
    <p className="buy-kicker">Dành cho kỹ thuật viên</p>
    <h1 id="buy-setup-title" ref={heading} tabIndex={-1}>{reason === 'repair' ? 'Ghép lại máy' : 'Cài đặt máy'}</h1>
    <div className="buy-result-description">
      <p>{SETUP_REASON_TEXT[reason]}</p>
      {reason !== 'repair' && <p className="buy-state-next">Khách hàng: máy chưa bán được lúc này, vui lòng liên hệ nhân viên vận hành.</p>}
    </div>
    <form className="buy-setup-form" onSubmit={submit} noValidate>
      <label><span>Mã ghép<span aria-hidden="true" className="buy-required"> *</span></span>
        <input ref={codeInput} name="code" value={code} onChange={event => setCode(formatPairingInput(event.target.value))} placeholder="XXXX-XXXX" maxLength={9}
          autoComplete="off" autoCapitalize="characters" autoCorrect="off" spellCheck={false} inputMode="text" required
          aria-invalid={problem && left === 0 ? true : undefined} aria-describedby={problem ? 'buy-setup-problem' : 'buy-setup-code-hint'} />
        <small id="buy-setup-code-hint">8 ký tự, gõ có hoặc không có dấu gạch.</small>
      </label>
      <label>Tên thiết bị
        <input name="deviceLabel" value={label} onChange={event => setLabel(event.target.value)} maxLength={DEVICE_LABEL_MAX} autoComplete="off" placeholder="Ví dụ: Tablet sảnh A" aria-describedby="buy-setup-label-hint" />
        <small id="buy-setup-label-hint">Không bắt buộc, tối đa {DEVICE_LABEL_MAX} ký tự.</small>
      </label>
      {problem && <p id="buy-setup-problem" role="alert" className="buy-error">{problem}</p>}
      <div className="buy-setup-actions">
        <button type="submit" className="buy-primary" disabled={busy || left > 0}>{left > 0 ? `Thử lại sau ${left} giây` : busy ? 'Đang ghép…' : 'Ghép máy'}</button>
        {onCancel && <button type="button" onClick={onCancel}>Hủy, giữ khóa hiện tại</button>}
      </div>
    </form>
  </section>
}

const MACHINE_STATUS_TEXT: Record<string, string> = { ACTIVE: 'Đang hoạt động', MAINTENANCE: 'Đang bảo trì', INACTIVE: 'Ngừng hoạt động' }

/** Machine, device and key of this tablet (GET /kiosk/me), with "Ghép lại" and "Bỏ ghép". The key itself is never shown. */
function SettingsScreen({ heading, machine, onClose, onRepair, onUnpair }: {
  heading: RefObject<HTMLHeadingElement | null>; machine: KioskIdentity | null; onClose: () => void; onRepair: () => void; onUnpair: () => void
}) {
  return <section className="buy-result buy-setup" aria-labelledby="buy-setup-title">
    <p className="buy-kicker">Dành cho kỹ thuật viên</p>
    <h1 id="buy-setup-title" ref={heading} tabIndex={-1}>Cài đặt máy</h1>
    <dl className="buy-setup-info">
      <dt>Máy</dt><dd>{machine ? `${machine.machineCode} · ${machine.machineName}` : 'Đang kiểm tra…'}</dd>
      <dt>Trạng thái</dt><dd>{MACHINE_STATUS_TEXT[machine?.machineStatus ?? ''] ?? '—'}</dd>
      <dt>Thiết bị</dt><dd>{machine?.deviceLabel || 'Chưa đặt tên'}</dd>
      <dt>Cách cấp khóa</dt><dd>{issuedViaText(machine?.issuedVia)}</dd>
      <dt>Mã định danh khóa</dt><dd className="buy-setup-id">{machine?.credentialId ?? '—'}</dd>
    </dl>
    <div className="buy-setup-actions">
      <button className="buy-primary" onClick={onClose}>Quay lại bán hàng</button>
      <button onClick={onRepair}>Ghép lại</button>
      <button className="buy-setup-danger" onClick={onUnpair}>Bỏ ghép</button>
    </div>
  </section>
}

/** Pairing done: which machine this tablet now sells for, then the catalog (button or after a few seconds). */
function PairedScreen({ heading, identity, saved, secondsLeft: left, onContinue }: {
  heading: RefObject<HTMLHeadingElement | null>; identity: KioskIdentity | null; saved: boolean; secondsLeft: number; onContinue: () => void
}) {
  return <section className="buy-result buy-result-success buy-setup" aria-labelledby="buy-setup-title">
    <div className="buy-result-icon" aria-hidden="true"><span>✓</span></div>
    <p className="buy-kicker">Ghép thành công</p>
    <h1 id="buy-setup-title" ref={heading} tabIndex={-1}>{identity ? `Đã ghép với máy ${identity.machineCode}` : 'Đã ghép máy'}</h1>
    <div role="status" className="buy-result-description">
      {identity
        ? <p>{identity.machineName}{identity.deviceLabel ? <> · Thiết bị <strong>{identity.deviceLabel}</strong></> : null}</p>
        : <p>Chưa kiểm tra lại được máy do lỗi kết nối; máy tự kiểm tra khi vào bán hàng.</p>}
      {!saved && <p className="buy-state-next">Trình duyệt không cho lưu khóa trên thiết bị: máy chỉ bán được tới khi tải lại trang. Hãy cho phép lưu trữ cho trang này rồi ghép lại.</p>}
    </div>
    <div className="buy-result-actions"><button className="buy-primary" onClick={onContinue}>Bắt đầu bán hàng <Icon name="arrow" /></button><small>Tự vào danh mục sau {left} giây</small></div>
  </section>
}

function StateScreen({ title, text, next, foot, spinner = false, tone = 'warn', heading }: {
  title: string; text: string; next: string; foot?: ReactNode; spinner?: boolean; tone?: 'warn' | 'calm'; heading?: RefObject<HTMLHeadingElement | null>
}) {
  return <section className={`buy-result buy-state buy-state-${tone}`} aria-labelledby="buy-state-title">
    <div className="buy-result-icon" aria-hidden="true">{spinner ? <span className="buy-spinner" /> : <span>{tone === 'calm' ? '…' : '!'}</span>}</div>
    <h1 id="buy-state-title" ref={heading} tabIndex={-1}>{title}</h1>
    <div role="status" className="buy-result-description"><p>{text}</p><p className="buy-state-next">{next}</p></div>
    {foot && <p className="buy-state-foot">{foot}</p>}
  </section>
}

function EndedScreen({ reason, order, returnLeft, onHome, heading }: {
  reason: 'cancelled' | 'expired'; order: KioskOrder; returnLeft: number; onHome: () => void; heading: RefObject<HTMLHeadingElement | null>
}) {
  const charged = chargeOutcome(order) === 'paid-late'
  return <section className="buy-result buy-result-cancelled" aria-labelledby="buy-result-title">
    <div className="buy-result-icon" aria-hidden="true"><span>!</span></div>
    <p className="buy-kicker">{reason === 'cancelled' ? 'Đơn đã hủy' : 'Hết thời gian thanh toán'}</p>
    <h1 id="buy-result-title" ref={heading} tabIndex={-1}>{reason === 'cancelled' ? 'Đơn hàng đã hủy' : 'Đơn hàng đã hết hạn'}</h1>
    <div role="status" className="buy-result-description">
      {charged
        ? <p>Hệ thống ghi nhận một khoản thanh toán đến sau khi đơn kết thúc. Vui lòng báo nhân viên mã đơn bên dưới để được hoàn tiền.</p>
        : <p><strong className="buy-not-charged">Bạn chưa bị trừ tiền.</strong> {reason === 'cancelled' ? 'Hộp trái cây đã được trả lại máy.' : 'Máy chưa nhận được thanh toán trong thời gian giữ hàng nên đã trả hộp lại.'} Đừng chuyển tiền vào mã QR cũ.</p>}
    </div>
    <OrderCode code={order.orderCode} large={charged} />
    <div className="buy-result-actions"><button className="buy-primary" onClick={onHome}>Về danh sách sản phẩm <Icon name="arrow" /></button><small>Tự về màn hình chính sau {returnLeft} giây</small></div>
  </section>
}

/** Discount of the order as the server snapshotted it (FE 7.5): nothing when the order has none or the API does not send it. */
function OrderDiscount({ order }: { order: KioskOrder }) {
  const discount = orderDiscount(order)
  if (discount <= 0) return null
  const line = order.items?.length === 1 ? lineView(order.items[0]) : undefined
  return <p className="buy-pay-discount">
    <span className="buy-discount-tag">{line?.unit.tag ?? 'Giảm giá'}</span>
    <span>{discountReasonText(order.items?.[0]?.discountReason)}: đã giảm <b>{money(discount)}</b>{line?.unit.original && <>, giá gốc <s>{line.unit.original}</s></>}</span>
  </p>
}

function OrderCode({ code, large = false, machineCode }: { code: string | undefined; large?: boolean; machineCode?: string }) {
  return <div className={`buy-order-code${large ? ' buy-order-code-large' : ''}`}>
    <span>Mã đơn</span><strong>{code ?? '—'}</strong>{machineCode && <small>Máy {machineCode}</small>}
  </div>
}

function PaymentPanel({ screen, problem, creating, reconnecting, serverNow, waitLeft, onRenew }: {
  screen: Screen; problem: PaymentProblem; creating: boolean; reconnecting: boolean; serverNow: number; waitLeft: number; onRenew: () => void
}) {
  const [mockPaying, setMockPaying] = useState(false)
  const waiting = (label: string) => <div className="buy-qr-sample" role="status"><span className="buy-spinner" /><strong>{label}</strong></div>
  if (screen.kind === 'creating') return waiting('Đang giữ hàng cho bạn…')
  if (screen.kind !== 'order') return null
  const view = screen.view
  if (problem === 'provider' || problem === 'network') return <div className="buy-qr-sample" role="alert">
    <strong>{problem === 'provider' ? 'Cổng thanh toán đang bận' : 'Chưa tạo được mã thanh toán'}</strong>
    <span>Bạn chưa bị trừ tiền. Hộp vẫn được giữ cho bạn.</span>
    <button className="buy-primary" disabled={creating} onClick={onRenew}>{creating ? 'Đang thử lại…' : 'Thử lại'}</button>
  </div>
  // 429 on POST /kiosk/orders/{id}/payments: "Thử lại" only after Retry-After.
  if (problem === 'busy') return <div className="buy-qr-sample" role="alert">
    <strong>Hệ thống thanh toán đang bận</strong>
    <span>Bạn chưa bị trừ tiền. Hộp vẫn được giữ cho bạn.</span>
    <button className="buy-primary" disabled={creating || waitLeft > 0} onClick={onRenew}>{waitLeft > 0 ? `Thử lại sau ${waitLeft} giây` : creating ? 'Đang thử lại…' : 'Thử lại'}</button>
  </div>
  if (problem === 'conflict' && view.kind !== 'qr') return <div className="buy-qr-sample" role="alert">
    <strong>Không tạo thêm được mã QR cho đơn này</strong>
    <span>Bạn chưa bị trừ tiền. Vui lòng hủy đơn và chọn lại.</span>
  </div>
  if (view.kind === 'qr-expired') return <div className="buy-qr-sample" role="alert">
    <strong>Mã QR đã hết hạn</strong><span>Bạn chưa bị trừ tiền. Đừng chuyển tiền vào mã cũ.</span>
    {view.canRenew ? <button className="buy-primary" disabled={creating} onClick={onRenew}>{creating ? 'Đang tạo…' : 'Tạo mã QR mới'}</button> : <span>Hết thời gian giữ hàng, đơn sẽ tự hủy.</span>}
  </div>
  if (view.kind !== 'qr') return waiting('Đang tạo mã thanh toán…')
  const left = secondsLeft(view.deadline, serverNow)
  const backendMock = BACKEND_MOCK_PAY && view.qrCode.startsWith('MOCK-QR|')
  return <>
    <QrImage text={view.qrCode} alt={`Mã QR thanh toán ${money(view.amount)}`} label="Mã QR thanh toán" />
    <p className="buy-qr-amount">Số tiền: <strong>{money(view.amount)}</strong></p>
    {backendMock && <>
      <button type="button" className="buy-mock-pay" disabled={mockPaying} onClick={async () => {
        setMockPaying(true)
        try {
          const isCol2 = screen.product?.sku === 'DEV-WATERMELON' || screen.product?.productId === '40000000-0000-0000-0000-000000000002' || /watermelon|dưa/i.test(screen.product?.name ?? '')
          const { simulateMockPayment } = await import('../kiosk/mock-pay')
          await simulateMockPayment(view.qrCode, screen.order.orderCode, isCol2 ? 2 : 1)
        } finally { setTimeout(() => setMockPaying(false), 2000) }
      }}>{mockPaying ? 'Đang xác nhận thanh toán…' : 'Giả lập thanh toán thành công (Mock Pay)'}</button>
      <small>Mã thử nghiệm (MOCK): ứng dụng ngân hàng không thanh toán được.</small>
    </>}
    <p className="buy-wait" role="status"><span /> {reconnecting ? 'Đang kết nối lại… Nếu bạn đã chuyển tiền, đừng chuyển lại.' : left === 0 ? 'Đang kiểm tra kết quả thanh toán…' : 'Đang chờ xác nhận thanh toán'}</p>
  </>
}

function Countdown({ screen, serverNow }: { screen: Screen; serverNow: number }) {
  if (screen.kind !== 'order') return <div className="buy-countdown" aria-hidden="true"><span>Thời gian giữ hàng</span><strong>…</strong></div>
  const deadline = screen.view.kind === 'qr' ? screen.view.deadline : (screen.order.expiresAt ? Date.parse(screen.order.expiresAt) : undefined)
  const left = secondsLeft(deadline, serverNow, holdSeconds(screen.order))
  if (left === undefined) return <div className="buy-countdown" />
  const minutes = Math.floor(left / 60), seconds = left % 60
  return <div className="buy-countdown" data-warn={left <= COUNTDOWN_WARN_SECONDS || undefined} role="timer" aria-label={`Còn ${minutes} phút ${seconds} giây để thanh toán`}>
    <span>{left === 0 ? 'Đã hết thời gian thanh toán' : 'Thời gian còn lại'}</span><strong>{formatCountdown(left)}</strong>
  </div>
}

/**
 * The report QR of this machine: the URL comes from GET /kiosk/incident-report-link (the machine's report token, plus
 * the order code after a failed dispense when the order is this machine's), read each time the dialog opens so a
 * rotated token shows at once. Never built by the kiosk.
 */
function IncidentPanel({ api, machine, orderCode, orderId }: { api: KioskApi; machine: KioskIdentity | null; orderCode?: string; orderId?: string }) {
  const [link, setLink] = useState<{ url: string | null; problem: string; byOrder?: boolean } | null>(null)
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    const controller = new AbortController()
    api.incidentReportLink(orderCode, controller.signal, orderId).then(
      result => {
        if (controller.signal.aborted) return
        const url = safeReportUrl(result.data?.url)
        setLink(url ? { url, problem: '', byOrder: result.data?.kind === 'ORDER' } : { url: null, problem: reportLinkProblem(undefined) })
      },
      error => { if (!controller.signal.aborted) setLink({ url: null, problem: reportLinkProblem(error) }) },
    )
    return () => controller.abort()
  }, [api, orderCode, orderId, attempt])
  return <div className="buy-incident-panel">
    {link?.byOrder
      ? <p>Quét mã bằng điện thoại để báo <strong>đã trả tiền nhưng không nhận hàng, nhận sai món hoặc trái cây hư</strong>. Trang mở sẵn đơn <strong>{orderCode}</strong>, không cần nhập mã đơn; đường dẫn dùng được trong 7 ngày. Nếu được hoàn tiền, tiền chuyển về tài khoản bạn khai.</p>
      : orderCode
      ? <p>Quét mã bằng điện thoại để báo <strong>đã trả tiền nhưng không nhận hàng</strong>. Trang báo sự cố mở đúng máy{machine ? <> <strong>{machine.machineCode}</strong></> : null} và điền sẵn mã đơn <strong>{orderCode}</strong>; bạn không cần nhập lại.</p>
      : <p>Quét mã bằng điện thoại để báo sự cố</p>}
    {link?.url
      ? <><QrImage text={link.url} alt="Mã QR mở trang báo sự cố của máy này" label="Mã QR báo sự cố" /><p className="buy-incident-url">{link.url}</p></>
      : link
        ? <><p role="alert" className="buy-error">{link.problem}</p><div className="buy-dialog-actions"><button className="buy-primary" onClick={() => { setLink(null); setAttempt(value => value + 1) }}>Thử lại</button></div></>
        : <div className="buy-qr-sample" role="status" aria-label="Đang tạo mã QR báo sự cố"><span className="buy-spinner" /></div>}
  </div>
}

/** A catalog photo that cannot be loaded (blob gone, tablet offline) gives way to the neutral drawing, once. */
function showPlaceholder(event: SyntheticEvent<HTMLImageElement>) {
  const img = event.currentTarget
  if (!img.src.endsWith(placeholderImage)) img.src = placeholderImage
}

/** Renders a QR payload (VietQR text or a link) as an image on the client. */
function QrImage({ text, alt, label }: { text: string; alt: string; label: string }) {
  const [src, setSrc] = useState('')
  useEffect(() => {
    let active = true
    QRCode.toDataURL(text, { errorCorrectionLevel: 'M', margin: 2, width: 480 }).then(url => { if (active) setSrc(url) }, () => { if (active) setSrc('') })
    return () => { active = false }
  }, [text])
  return src ? <img className="buy-qr-image" src={src} alt={alt} title={label} width={360} height={360} /> : <div className="buy-qr-sample" role="status" aria-label={`Đang tạo ${label.toLowerCase()}`}><span className="buy-spinner" /></div>
}
