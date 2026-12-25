import { Dialog as SheetPrimitive } from 'radix-ui'
import { XIcon } from 'lucide-react'
import type { ComponentProps } from 'react'
import { cn } from '../../lib/cn.ts'

export const Sheet = SheetPrimitive.Root
export const SheetTrigger = SheetPrimitive.Trigger
export const SheetClose = SheetPrimitive.Close

const SIDES = {
  right: 'inset-y-0 right-0 h-full w-full border-l sm:max-w-md data-[state=open]:slide-in-from-right data-[state=closed]:slide-out-to-right',
  left: 'inset-y-0 left-0 h-full w-[min(20rem,85vw)] rounded-r-panel border-r data-[state=open]:slide-in-from-left data-[state=closed]:slide-out-to-left',
  // ko 19/12/2026: forms open as a centred window that fits the screen (its body scrolls), over a lightly blurred page.
  center: 'top-1/2 left-1/2 max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-2xl -translate-x-1/2 -translate-y-1/2 overflow-hidden rounded-panel border shadow-dialog data-[state=open]:fade-in-0 data-[state=open]:zoom-in-95 data-[state=closed]:fade-out-0 data-[state=closed]:zoom-out-95',
}

/** `closeDisabled` turns off the × button (for example while a form is being saved). */
export function SheetContent({ className, children, side = 'right', closeDisabled = false, ...props }: ComponentProps<typeof SheetPrimitive.Content> & { side?: keyof typeof SIDES; closeDisabled?: boolean }) {
  return <SheetPrimitive.Portal>
    <SheetPrimitive.Overlay className={cn('fixed inset-0 z-50 bg-[rgb(19_32_12/0.7)] backdrop-blur-[3px] data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=closed]:animate-out data-[state=closed]:fade-out-0')} />
    <SheetPrimitive.Content className={cn('ui-root fixed z-50 flex flex-col gap-4 bg-card shadow-lg ease-[cubic-bezier(0.16,1,0.3,1)] data-[state=open]:animate-in data-[state=open]:duration-250 data-[state=closed]:animate-out data-[state=closed]:duration-200', SIDES[side], className)} {...props}>
      {children}
      <SheetPrimitive.Close disabled={closeDisabled} className="absolute top-2.5 right-2.5 grid size-10 place-items-center rounded-full text-muted-foreground transition-colors hover:bg-accent hover:text-accent-foreground focus-visible:ring-3 focus-visible:ring-ring/40 disabled:pointer-events-none disabled:opacity-30">
        <XIcon className="size-4" /><span className="sr-only">Đóng</span>
      </SheetPrimitive.Close>
    </SheetPrimitive.Content>
  </SheetPrimitive.Portal>
}

export function SheetTitle({ className, ...props }: ComponentProps<typeof SheetPrimitive.Title>) {
  return <SheetPrimitive.Title className={cn('font-bold text-foreground', className)} {...props} />
}
export function SheetDescription({ className, ...props }: ComponentProps<typeof SheetPrimitive.Description>) {
  return <SheetPrimitive.Description className={cn('text-sm text-muted-foreground', className)} {...props} />
}
