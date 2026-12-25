import type { ComponentProps } from 'react'
import { cn } from '../../lib/cn.ts'

export const control = 'min-h-11 w-full max-w-full min-w-0 rounded-lg border border-input bg-background px-3.5 py-2 text-sm font-normal transition-[background-color,border-color,box-shadow] duration-200 ease-out outline-none placeholder:text-muted-foreground hover:border-border-strong focus-visible:border-primary focus-visible:bg-card focus-visible:ring-3 focus-visible:ring-primary/20 aria-invalid:border-destructive disabled:cursor-not-allowed disabled:opacity-50'
const editable = 'read-only:bg-muted read-only:text-muted-foreground'

export function Input({ className, ...props }: ComponentProps<'input'>) {
  return <input data-slot="input" className={cn(control, editable, className)} {...props} />
}

export function NativeSelect({ className, ...props }: ComponentProps<'select'>) {
  return <select data-slot="select" className={cn(control, className)} {...props} />
}

export function Textarea({ className, ...props }: ComponentProps<'textarea'>) {
  return <textarea data-slot="textarea" className={cn(control, editable, 'min-h-25 resize-y', className)} {...props} />
}
