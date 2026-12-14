import { Children, useId, useState } from 'react'
import type { ReactNode } from 'react'
import { ChevronDown, SlidersHorizontal, X } from 'lucide-react'
import { cn } from '../../lib/cn.ts'
import { Button } from './button.tsx'

interface FilterBarProps {
  children: ReactNode
  /** Number of filters in effect; with `onClear`, above zero shows the clear button. */
  activeCount?: number
  onClear?: () => void
  /**
   * What the filters apply to, when several filter bars share a screen: the clear button is then named
   * "Xóa bộ lọc (1) – sự kiện" (the visible text stays first, as WCAG 2.5.3 asks).
   */
  clearContext?: string
  className?: string
}

/** Phones fold a bar with more filters than this behind a "Bộ lọc" button, so the list starts on the first screen. */
const FOLD_OVER = 2

/**
 * Filter row above a list. Wide screens: filters sit on an even grid (same column widths, rows aligned). Phones: one
 * column, folded behind "Bộ lọc (n)" when there are more than two filters. Filter values live in the URL.
 */
export function FilterBar({ children, activeCount = 0, onClear, clearContext, className }: FilterBarProps) {
  const [open, setOpen] = useState(false)
  const id = useId()
  const foldable = Children.toArray(children).filter(Boolean).length > FOLD_OVER
  const clear = onClear && activeCount > 0
    ? (extra?: string) => <Button type="button" variant="ghost" className={extra} aria-label={clearContext ? `Xóa bộ lọc (${activeCount}) – ${clearContext}` : undefined} onClick={onClear}><X aria-hidden="true" />Xóa bộ lọc ({activeCount})</Button>
    : undefined
  return <div data-slot="filter-bar" className={cn('mb-4', className)}>
    {foldable && <div className="mb-3 flex flex-wrap items-center gap-2 min-[681px]:hidden">
      <Button type="button" variant="outline" aria-expanded={open} aria-controls={id} onClick={() => setOpen(value => !value)}>
        <SlidersHorizontal aria-hidden="true" />Bộ lọc{activeCount > 0 ? ` (${activeCount})` : ''}
        <ChevronDown aria-hidden="true" className={cn('transition-transform duration-150', open && 'rotate-180')} />
      </Button>
      {clear?.()}
    </div>}
    <div id={id} role="group" aria-label="Bộ lọc"
      className={cn(
        'grid grid-cols-[repeat(auto-fill,minmax(11rem,1fr))] items-end gap-3 max-[680px]:grid-cols-1',
        '[&>[data-slot=form-field]]:mb-0! [&>*]:min-w-0',
        'min-[681px]:[&>[data-slot=form-field]:has(input[type=search])]:col-span-2',
        '[&>:not([data-slot=form-field])]:justify-self-start',
        foldable && !open && 'max-[680px]:hidden',
      )}>
      {children}
      {clear?.(foldable ? 'max-[680px]:hidden' : undefined)}
    </div>
  </div>
}
