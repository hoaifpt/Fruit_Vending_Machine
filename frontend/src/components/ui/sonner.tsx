import { useSyncExternalStore } from 'react'
import { Toaster as Sonner } from 'sonner'
import type { ToasterProps } from 'sonner'

/** Phones (Tailwind `max-sm`): toasts go to the top, where they do not cover the actions at the bottom of the screen. */
const PHONE = '(max-width: 639.98px)'
function subscribe(change: () => void) {
  const query = window.matchMedia(PHONE)
  query.addEventListener('change', change)
  return () => query.removeEventListener('change', change)
}
const isPhone = () => window.matchMedia(PHONE).matches

export function Toaster(props: ToasterProps) {
  const phone = useSyncExternalStore(subscribe, isPhone, () => false)
  return <Sonner position={phone ? 'top-center' : 'bottom-center'} closeButton className="ui-root" toastOptions={{ classNames: { toast: 'font-sans !rounded-xl !text-sm !text-white !shadow-2xl', default: '!border-[#3d6330] !bg-[#264319]', success: '!border-[#3d6330] !bg-[#264319]', error: '!border-[#e11d48] !bg-[#881337]', warning: '!border-[#d97706] !bg-[#78350f]', info: '!border-[#3b82f6] !bg-[#1e3a5f]',
    title: '!font-semibold', description: '!text-white/90', closeButton: '!border-border !bg-popover !text-popover-foreground' } }} {...props} />
}
