import { cva } from 'class-variance-authority'
import type { VariantProps } from 'class-variance-authority'
import { Slot } from 'radix-ui'
import type { ComponentProps } from 'react'
import { cn } from '../../lib/cn.ts'

// Bold, rounded buttons: flat (no shadow), one hairline border on outline, and every variant names its own text colour (on
// rest and hover) so text never inherits a colour that clashes with the button's background. Filled hovers go darker
// via the *-hover tokens instead of fading. Text/background pairs are locked by tests/button-contrast.test.mjs.
export const buttonVariants = cva(
  "inline-flex shrink-0 items-center justify-center gap-2 rounded-lg text-sm font-bold whitespace-nowrap transition-[color,background-color,border-color,box-shadow,transform] duration-200 ease-out outline-none select-none focus-visible:ring-3 focus-visible:ring-ring/40 active:scale-[0.98] motion-reduce:active:scale-100 disabled:pointer-events-none disabled:opacity-50 [&_svg]:pointer-events-none [&_svg]:shrink-0 [&_svg:not([class*='size-'])]:size-4",
  {
    variants: {
      variant: {
        default: 'bg-primary text-primary-foreground hover:bg-primary-hover hover:text-primary-foreground',
        accent: 'bg-highlight text-highlight-foreground hover:bg-highlight-hover hover:text-highlight-foreground',
        destructive: 'bg-destructive text-destructive-foreground hover:bg-destructive-hover hover:text-destructive-foreground',
        outline: 'border border-primary/30 bg-accent text-accent-foreground hover:border-ring hover:bg-status-success hover:text-status-success-foreground',
        'destructive-outline': 'border border-status-danger-foreground/25 bg-status-danger text-status-danger-foreground hover:border-status-danger-foreground/60',
        // Row buttons coloured by meaning, like the tables of Cap Nong (ko 22/12/2026): blue opens, green finishes a step,
        // amber changes something, red (destructive-outline) stops or cancels. Tinted fills, so they stand out from the
        // table in light and dark.
        view: 'border border-status-info-foreground/25 bg-status-info text-status-info-foreground hover:border-status-info-foreground/60',
        confirm: 'border border-status-success-foreground/25 bg-status-success text-status-success-foreground hover:border-status-success-foreground/60',
        edit: 'border border-status-warning-foreground/25 bg-status-warning text-status-warning-foreground hover:border-status-warning-foreground/60',
        secondary: 'border border-primary/30 bg-accent text-accent-foreground hover:border-ring hover:bg-status-success hover:text-status-success-foreground',
        ghost: 'text-muted-foreground hover:bg-accent hover:text-accent-foreground',
        'destructive-ghost': 'text-destructive hover:bg-status-danger hover:text-status-danger-foreground',
        link: 'text-primary underline-offset-4 hover:underline',
      },
      size: {
        default: 'h-11 px-4 py-2',
        sm: 'h-10 gap-1.5 px-3 text-caption',
        lg: 'h-12 rounded-full px-6 text-base',
        icon: 'size-10',
        'icon-sm': 'size-9',
      },
    },
    // ko 19/12/2026: a ghost button with words (e.g. "Bật lại") gets a hairline border so it reads as a button;
    // icon-only ghost buttons (close ×, sidebar toggle) stay borderless.
    compoundVariants: [
      { variant: 'ghost', size: ['default', 'sm', 'lg'], className: 'border border-status-neutral-foreground/25 bg-status-neutral text-status-neutral-foreground' },
      { variant: 'destructive-ghost', size: ['default', 'sm', 'lg'], className: 'border border-status-danger-foreground/25 bg-status-danger text-status-danger-foreground hover:border-status-danger-foreground/60' },
    ],
    defaultVariants: { variant: 'default', size: 'default' },
  },
)

export function Button({ className, variant, size, asChild = false, ...props }: ComponentProps<'button'> & VariantProps<typeof buttonVariants> & { asChild?: boolean }) {
  const Component = asChild ? Slot.Root : 'button'
  return <Component data-slot="button" className={cn(buttonVariants({ variant, size, className }))} {...props} />
}
