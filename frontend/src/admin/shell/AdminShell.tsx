import { ChevronDown, ChevronRight, Home, KeyRound, Leaf, LogOut, Menu, Monitor, Moon, PanelLeft, Search, Sun } from 'lucide-react'
import { Fragment, useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import type { Role } from '../../api/session.ts'
import { Button } from '../../components/ui/button.tsx'
import { Dialog, DialogContent, DialogTitle } from '../../components/ui/dialog.tsx'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuRadioGroup, DropdownMenuRadioItem, DropdownMenuSeparator, DropdownMenuTrigger } from '../../components/ui/dropdown-menu.tsx'
import { Command, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList } from '../../components/ui/command.tsx'
import { Kbd } from '../../components/ui/kbd.tsx'
import { Sheet, SheetContent, SheetDescription, SheetTitle } from '../../components/ui/sheet.tsx'
import { Toaster } from '../../components/ui/sonner.tsx'
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from '../../components/ui/tooltip.tsx'
import { cn } from '../../lib/cn.ts'
import { groupOpen, readFolded, storeFolded, toggleFolded } from '../nav-groups.ts'
import { commandScore } from '../../lib/command-filter.ts'
import { linkHandler, navigate, publicPath } from '../../lib/router.ts'
import { useTheme } from '../../lib/theme.ts'
import type { ThemeChoice } from '../../lib/theme.ts'
import { breadcrumbFor } from '../routes.ts'
import { ChangePasswordDialog } from '../ChangePasswordDialog.tsx'
import type { NavItem, RouteMatch } from '../routes.ts'
import { NAV_ICONS } from './nav-icons.ts'
import { TopProgress } from './TopProgress.tsx'

const COLLAPSE_KEY = 'fruit-vending-sidebar-collapsed'
const ROLE_LABELS: Record<Role, string> = { ADMIN: 'Quản trị viên', STAFF: 'Nhân viên' }
const THEMES: { value: ThemeChoice; label: string; icon: typeof Sun }[] = [
  { value: 'light', label: 'Sáng', icon: Sun }, { value: 'dark', label: 'Tối', icon: Moon }, { value: 'system', label: 'Theo hệ thống', icon: Monitor },
]

/** Saved choice first; without one, laptops narrower than 1280px start with the icon rail so lists get the width. */
function readCollapsed() {
  let saved: string | null = null
  try { saved = localStorage.getItem(COLLAPSE_KEY) } catch { /* storage blocked */ }
  if (saved === '1' || saved === '0') return saved === '1'
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function' && window.matchMedia('(max-width: 1279px)').matches
}

interface ShellProps {
  nav: NavItem[]; route: RouteMatch | undefined; email: string; roles: Role[]; onLogout: () => void; children: ReactNode
  /** Alert bell of the top bar (FE 6.3), given only to accounts that may read alerts. */
  bell?: ReactNode
}

/** Management layout: collapsible sidebar (drawer on mobile), top bar with breadcrumb, Ctrl+K palette and menus. */
export function AdminShell({ nav, route, email, roles, onLogout, children, bell }: ShellProps) {
  const [collapsed, setCollapsed] = useState(readCollapsed)
  const [drawer, setDrawer] = useState(false)
  const [palette, setPalette] = useState(false)
  const [changingPassword, setChangingPassword] = useState(false)
  const { resolved } = useTheme()

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') { event.preventDefault(); setPalette(open => !open) }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])
  useEffect(() => setDrawer(false), [route?.page, route?.id])

  function toggleCollapsed() {
    setCollapsed(value => {
      try { localStorage.setItem(COLLAPSE_KEY, value ? '0' : '1') } catch { /* storage blocked */ }
      return !value
    })
  }

  const onChangePassword = () => setChangingPassword(true)
  const account = { email, roles, onLogout, onChangePassword }
  return <TooltipProvider delayDuration={300}>
    <div className="ui-root flex min-h-svh bg-background text-foreground antialiased">
      <TopProgress />
      <a href="#admin-main" className="fixed top-2 left-2 z-[70] -translate-y-16 rounded-md bg-primary px-3 py-2 text-sm text-primary-foreground transition-transform focus:translate-y-0">Đến nội dung</a>

      <aside className={cn('sticky top-0 hidden h-svh print:hidden! shrink-0 flex-col border-r border-sidebar-border bg-sidebar text-sidebar-foreground transition-[width] duration-200 ease-out lg:flex', collapsed ? 'w-[3.75rem]' : 'w-60')}>
        <SidebarBody nav={nav} route={route} collapsed={collapsed} />
      </aside>

      <Sheet open={drawer} onOpenChange={setDrawer}>
        <SheetContent side="left" className="w-72 gap-0 border-sidebar-border bg-sidebar p-0 text-sidebar-foreground">
          <SheetTitle className="sr-only">Điều hướng</SheetTitle>
          <SheetDescription className="sr-only">Các khu vực quản trị</SheetDescription>
          <SidebarBody nav={nav} route={route} collapsed={false} />
        </SheetContent>
      </Sheet>

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-30 flex h-14 print:hidden items-center gap-2 border-b bg-background/85 px-3 backdrop-blur supports-[backdrop-filter]:bg-background/70 sm:px-5">
          <Button variant="ghost" size="icon-sm" className="lg:hidden" aria-label="Mở điều hướng" onClick={() => setDrawer(true)}><Menu /></Button>
          <Tooltip>
            <TooltipTrigger asChild>
              <Button variant="ghost" size="icon-sm" className="hidden lg:inline-flex" aria-label={collapsed ? 'Mở rộng thanh bên' : 'Thu gọn thanh bên'} aria-pressed={collapsed} onClick={toggleCollapsed}><PanelLeft /></Button>
            </TooltipTrigger>
            <TooltipContent>{collapsed ? 'Mở rộng thanh bên' : 'Thu gọn thanh bên'}</TooltipContent>
          </Tooltip>
          <div className="mx-1 hidden h-5 w-px bg-border sm:block" />
          <Breadcrumb route={route} />
          <div className="ml-auto flex items-center gap-1.5">
            <Button variant="outline" size="sm" className="w-9 justify-start px-0 text-muted-foreground sm:w-56 sm:px-3" onClick={() => setPalette(true)}>
              {/* Named by its visible text (WCAG 2.5.3); icon-only on phones, where the sr-only copy names it. */}
              <Search className="mx-auto sm:mx-0" aria-hidden="true" /><span className="sr-only sm:hidden">Tìm màn hình</span><span className="hidden flex-1 text-left font-normal sm:inline">Tìm màn hình…</span><Kbd className="hidden sm:inline-flex">Ctrl K</Kbd>
            </Button>
            {bell}
            <div className="mx-1 h-5 w-px bg-border" aria-hidden="true" />
            <AccountMenu {...account} />
          </div>
        </header>
        <main id="admin-main" tabIndex={-1} className="vt-content admin-app mx-auto text-[14px] leading-normal text-foreground w-full max-w-[1400px] flex-1 px-4 py-6 outline-none sm:px-6 lg:px-8 lg:py-8">{children}</main>
      </div>

      <CommandPalette open={palette} onOpenChange={setPalette} nav={nav} onLogout={onLogout} onChangePassword={onChangePassword} />
      {changingPassword && <ChangePasswordDialog close={() => setChangingPassword(false)} />}
      <Toaster theme={resolved} />
    </div>
  </TooltipProvider>
}

function SidebarBody({ nav, route, collapsed }: { nav: NavItem[]; route: RouteMatch | undefined; collapsed: boolean }) {
  const groups = [...new Set(nav.map(item => item.group))]
  const [folded, setFolded] = useState(readFolded)
  const currentGroup = nav.find(item => !!route && item.match.includes(route.page))?.group
  return <>
    <div className={cn('flex h-14 shrink-0 items-center gap-2.5 border-b border-sidebar-border', collapsed ? 'justify-center px-0' : 'px-4')}>
      {/* The accessible name starts with the visible text (WCAG 2.5.3); the destination is added for screen readers only. */}
      <a href="/" className="flex min-w-0 items-center gap-2.5 rounded-md">
        <span className="grid size-8 shrink-0 place-items-center rounded-lg bg-primary text-primary-foreground"><Leaf className="size-4" aria-hidden="true" /></span>
        {collapsed
          ? <span className="sr-only">Fruit Vending, về trang giới thiệu</span>
          : <span className="min-w-0 leading-tight"><span className="block truncate text-sm font-semibold text-foreground">Fruit Vending</span><span className="block truncate text-xs text-muted-foreground">Quản trị</span><span className="sr-only">, về trang giới thiệu</span></span>}
      </a>
    </div>
    <nav aria-label="Quản trị" className="flex-1 overflow-y-auto px-2 py-3">
      {groups.map(group => {
        // Icon-only sidebar: every group shows (no headers to click).
        const open = collapsed || groupOpen(group, folded, currentGroup)
        const listId = `nav-group-${groups.indexOf(group)}`
        return <div key={group} className="mb-4 last:mb-0">
          {collapsed
            ? <div className="mx-auto mb-2 h-px w-6 bg-sidebar-border first:hidden" />
            : <button type="button" aria-expanded={open} aria-controls={listId} disabled={group === currentGroup}
              title={group === currentGroup ? 'Nhóm của trang đang mở' : open ? `Thu gọn ${group}` : `Mở rộng ${group}`}
              onClick={() => setFolded(previous => { const next = toggleFolded(previous, group); storeFolded(next); return next })}
              className="mb-1 flex w-full items-center justify-between rounded-md px-2.5 py-0.5 text-left text-xs! font-medium text-muted-foreground transition-colors hover:text-foreground focus-visible:ring-3 focus-visible:ring-ring/40 focus-visible:outline-none disabled:cursor-default disabled:hover:text-muted-foreground">
              <span>{group}</span>
              <ChevronDown aria-hidden="true" className={cn('size-3.5 transition-transform duration-150', !open && '-rotate-90', group === currentGroup && 'opacity-0')} />
            </button>}
          {open && <ul id={listId} className="grid gap-0.5">
            {nav.filter(item => item.group === group).map(item => {
              const current = !!route && item.match.includes(route.page)
              const Icon = NAV_ICONS[item.to]
              const link = <a href={publicPath(item.to)} onClick={linkHandler(item.to)} aria-current={current ? 'page' : undefined}
                className={cn('group/nav relative flex h-9 items-center gap-2.5 rounded-md px-2.5 text-sm transition-colors duration-150',
                  collapsed && 'justify-center px-0',
                  current ? 'bg-sidebar-accent font-medium text-foreground' : 'text-sidebar-foreground hover:bg-sidebar-accent/70 hover:text-foreground')}>
                {current && <span className="absolute inset-y-2 left-0 w-0.5 rounded-full bg-primary" />}
                {Icon && <Icon className={cn('size-4 shrink-0', current ? 'text-primary' : 'text-muted-foreground group-hover/nav:text-foreground')} />}
                {!collapsed && <span className="truncate">{item.label}</span>}
              </a>
              return <li key={item.to}>{collapsed ? <Tooltip><TooltipTrigger asChild>{link}</TooltipTrigger><TooltipContent side="right">{item.label}</TooltipContent></Tooltip> : link}</li>
            })}
          </ul>}
        </div>
      })}
    </nav>
  </>
}

/** Account menu at the far right of the top bar: a round avatar; email, role, home page and sign out open below it. */
function AccountMenu({ email, roles, onLogout, onChangePassword }: { email: string; roles: Role[]; onLogout: () => void; onChangePassword: () => void }) {
  const initial = (email[0] ?? '?').toUpperCase()
  const roleText = roles.map(role => ROLE_LABELS[role]).join(' · ')
  const { choice, setTheme } = useTheme()
  return <DropdownMenu>
    <DropdownMenuTrigger asChild>
      <button type="button" aria-label={`Tài khoản: ${email || 'Tài khoản'}`}
        className="grid size-9 shrink-0 place-items-center rounded-full transition-colors hover:bg-accent focus-visible:ring-2 focus-visible:ring-ring/50 focus-visible:outline-none data-[state=open]:bg-accent">
        <span aria-hidden="true" className="grid size-8 place-items-center rounded-full bg-primary text-sm font-semibold text-primary-foreground">{initial}</span>
      </button>
    </DropdownMenuTrigger>
    <DropdownMenuContent side="bottom" align="end" className="w-60">
      <DropdownMenuLabel className="flex items-center gap-2.5 font-normal">
        <span aria-hidden="true" className="grid size-9 shrink-0 place-items-center rounded-full bg-primary text-sm font-semibold text-primary-foreground">{initial}</span>
        <span className="min-w-0"><span className="block truncate text-sm font-medium text-foreground">{email}</span><span className="block text-xs">{roleText}</span></span>
      </DropdownMenuLabel>
      <DropdownMenuSeparator />
      {/* ko 19/12/2026: the light / dark choice lives in the account menu. */}
      <DropdownMenuLabel className="text-xs font-normal">Giao diện</DropdownMenuLabel>
      <DropdownMenuRadioGroup value={choice} onValueChange={value => setTheme(value as ThemeChoice)}>
        {THEMES.map(theme => <DropdownMenuRadioItem key={theme.value} value={theme.value} onSelect={event => event.preventDefault()}><theme.icon />{theme.label}</DropdownMenuRadioItem>)}
      </DropdownMenuRadioGroup>
      <DropdownMenuSeparator />
      <DropdownMenuItem onSelect={() => { window.location.href = '/' }}><Home />Trang giới thiệu</DropdownMenuItem>
      <DropdownMenuItem onSelect={onChangePassword}><KeyRound />Đổi mật khẩu</DropdownMenuItem>
      <DropdownMenuItem variant="destructive" onSelect={onLogout}><LogOut />Đăng xuất</DropdownMenuItem>
    </DropdownMenuContent>
  </DropdownMenu>
}

function Breadcrumb({ route }: { route: RouteMatch | undefined }) {
  const trail = breadcrumbFor(route)
  if (!trail.length) return null
  return <nav aria-label="Vị trí" className="min-w-0">
    <ol className="flex min-w-0 items-center gap-1.5 text-sm text-muted-foreground">
      {trail.map((crumb, index) => {
        const last = index === trail.length - 1
        return <Fragment key={crumb.label}>
          {index > 0 && <ChevronRight className={cn('size-3.5 shrink-0', index === 1 && 'hidden md:block')} aria-hidden="true" />}
          <li className={cn('truncate', index === 0 && 'hidden md:block', last && 'font-medium text-foreground')} aria-current={last ? 'page' : undefined}>
            {crumb.to && !last ? <a href={publicPath(crumb.to)} onClick={linkHandler(crumb.to)} className="transition-colors hover:text-foreground">{crumb.label}</a> : crumb.label}
          </li>
        </Fragment>
      })}
    </ol>
  </nav>
}

function CommandPalette({ open, onOpenChange, nav, onLogout, onChangePassword }: { open: boolean; onOpenChange: (open: boolean) => void; nav: NavItem[]; onLogout: () => void; onChangePassword: () => void }) {
  const { setTheme } = useTheme()
  const groups = [...new Set(nav.map(item => item.group))]
  const run = (action: () => void) => { onOpenChange(false); action() }
  return <Dialog open={open} onOpenChange={onOpenChange}>
    <DialogContent className="max-w-xl p-0" aria-describedby={undefined}>
      <DialogTitle className="sr-only">Tìm kiếm và điều hướng</DialogTitle>
      {/* Ranked on the visible label (commandScore), with or without diacritics; group names are secondary keywords. */}
      <Command loop filter={commandScore}>
        <CommandInput autoFocus placeholder="Nhập tên màn hình hoặc thao tác…" />
        <CommandList>
          <CommandEmpty>Không tìm thấy kết quả.</CommandEmpty>
          {groups.map(group => <CommandGroup key={group} heading={group}>
            {nav.filter(item => item.group === group).map(item => {
              const Icon = NAV_ICONS[item.to]
              return <CommandItem key={item.to} value={item.label} keywords={[item.group]} onSelect={() => run(() => navigate(item.to))}>{Icon && <Icon />}{item.label}</CommandItem>
            })}
          </CommandGroup>)}
          <CommandGroup heading="Giao diện">
            {THEMES.map(theme => <CommandItem key={theme.value} value={`Giao diện: ${theme.label}`} keywords={['theme', theme.value]} onSelect={() => run(() => setTheme(theme.value))}><theme.icon />Giao diện: {theme.label}</CommandItem>)}
          </CommandGroup>
          <CommandGroup heading="Tài khoản">
            <CommandItem value="Đổi mật khẩu" keywords={['password', 'mat khau']} onSelect={() => run(onChangePassword)}><KeyRound />Đổi mật khẩu</CommandItem>
            <CommandItem value="Đăng xuất" keywords={['logout']} onSelect={() => run(onLogout)}><LogOut />Đăng xuất</CommandItem>
          </CommandGroup>
        </CommandList>
      </Command>
    </DialogContent>
  </Dialog>
}
