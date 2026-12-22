import { cva } from 'class-variance-authority'
import type { VariantProps } from 'class-variance-authority'
import { Slot } from 'radix-ui'
import type { ComponentProps } from 'react'
import { cn } from '../../lib/cn.ts'

// Minimal, flat buttons: no shadows, one hairline border on outline, and every variant names its own text colour (on
// rest and hover) so text never inherits a colour that clashes with the button's background. Filled hovers go darker
// via the *-hover tokens instead of fading. Text/background pairs are locked by tests/button-contrast.test.mjs.
export const buttonVariants = cva(
  "inline-flex shrink-0 items-center justify-center gap-2 rounded-md text-sm font-medium whitespace-nowrap transition-[color,background-color,border-color,box-shadow,transform] duration-150 ease-out outline-none select-none focus-visible:ring-3 focus-visible:ring-ring/40 active:translate-y-px disabled:pointer-events-none disabled:opacity-50 [&_svg]:pointer-events-none [&_svg]:shrink-0 [&_svg:not([class*='size-'])]:size-4",
  {
    variants: {
      variant: {
        default: 'bg-primary text-primary-foreground hover:bg-primary-hover hover:text-primary-foreground',
        destructive: 'bg-destructive text-destructive-foreground hover:bg-destructive-hover hover:text-destructive-foreground',
        outline: 'border border-border bg-card text-foreground hover:bg-accent hover:text-accent-foreground',
        'destructive-outline': 'border border-border bg-card text-destructive hover:border-destructive/40 hover:bg-status-danger hover:text-status-danger-foreground',
        secondary: 'bg-secondary text-secondary-foreground hover:bg-accent hover:text-accent-foreground',
        ghost: 'text-foreground hover:bg-accent hover:text-accent-foreground',
        'destructive-ghost': 'text-destructive hover:bg-status-danger hover:text-status-danger-foreground',
        link: 'text-primary underline-offset-4 hover:underline',
      },
      size: {
        default: 'h-9 px-4 py-2',
        sm: 'h-8 gap-1.5 px-3',
        lg: 'h-10 px-6',
        icon: 'size-9',
        'icon-sm': 'size-8',
      },
    },
    // ko 19/12/2026: a ghost button with words (e.g. "Bật lại") gets a hairline border so it reads as a button;
    // icon-only ghost buttons (close ×, sidebar toggle) stay borderless.
    compoundVariants: [
      { variant: 'ghost', size: ['default', 'sm', 'lg'], className: 'border border-border' },
      { variant: 'destructive-ghost', size: ['default', 'sm', 'lg'], className: 'border border-border hover:border-destructive/40' },
    ],
    defaultVariants: { variant: 'default', size: 'default' },
  },
)

export function Button({ className, variant, size, asChild = false, ...props }: ComponentProps<'button'> & VariantProps<typeof buttonVariants> & { asChild?: boolean }) {
  const Component = asChild ? Slot.Root : 'button'
  return <Component data-slot="button" className={cn(buttonVariants({ variant, size, className }))} {...props} />
}
