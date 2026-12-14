import { Apple, ListTodo, Bell, BellRing, Boxes, CalendarClock, ChartColumn, ClipboardList, CreditCard, HandCoins, KeyRound, LayoutDashboard, MessageSquareWarning, ReceiptText, Refrigerator, ScrollText, UserCog, Warehouse, Webhook } from 'lucide-react'
import type { LucideIcon } from 'lucide-react'

export const NAV_ICONS: Record<string, LucideIcon> = {
  '/admin/overview': LayoutDashboard,
  '/admin/my-work': ListTodo,
  '/admin/machines': Refrigerator,
  '/admin/products': Apple,
  '/admin/batches': Boxes,
  '/admin/inventory': Warehouse,
  '/admin/alerts': BellRing,
  '/admin/notifications': Bell,
  '/admin/tickets': ClipboardList,
  '/admin/customer-reports': MessageSquareWarning,
  '/admin/maintenance-schedules': CalendarClock,
  '/admin/orders': ReceiptText,
  '/admin/payments': CreditCard,
  '/admin/refunds': HandCoins,
  '/admin/webhook-logs': Webhook,
  '/admin/reports/revenue': ChartColumn,
  '/admin/users': UserCog,
  '/admin/roles': KeyRound,
  '/admin/audit-logs': ScrollText,
}
