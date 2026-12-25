// Bar chart (SVG) shared by R1 Báo cáo doanh thu and O1 Tổng quan. Scale and labels: chartScale / labelEvery of revenue.ts.
import { useId } from 'react'
import type { ReactNode } from 'react'
import { cn } from '../lib/cn.ts'
import { PANEL } from './payment-parts.tsx'
import { chartScale, labelEvery } from './revenue.ts'

export interface Bar { key: string; label: string; short: string; value: number }

/** Bar chart (SVG): a decorative copy of the table next to it for sighted users (the table holds the data). */
export function BarChart({ title, bars, legend, negativeLegend, format, axis, room = 8, className, note, hideTitle = false }: {
  /** The title is still read by screen readers; hidden when the page shows its own heading above. */
  hideTitle?: boolean
  title: string; bars: Bar[]; legend: string; negativeLegend?: string; format: (value: number) => string; axis: (value: number) => string; room?: number; className?: string; note?: string
}) {
  const titleId = useId()
  const values = bars.map(bar => bar.value)
  const scale = chartScale(values)
  const total = Math.max(values.length, 1)
  const width = total * 10, height = 100
  const y = (value: number) => height - ((value - scale.min) / (scale.max - scale.min)) * height
  const every = labelEvery(total, room)
  const best = bars.reduce<Bar | undefined>((top, bar) => !top || bar.value > top.value ? bar : top, undefined)
  const summary = `Biểu đồ cột ${title.toLowerCase()}, ${bars.length} cột${best && best.value > 0 ? `; cao nhất ${best.label}: ${format(best.value)}` : ''}. Số liệu chi tiết ở bảng.`
  return <figure aria-labelledby={titleId} className={cn(PANEL, 'mb-0 break-inside-avoid', className)}>
    <figcaption id={titleId} className={cn('mb-3 text-base font-semibold', hideTitle && 'sr-only')}>{title}{note && <span className="mt-0.5 block text-xs font-normal text-muted-foreground">{note}</span>}</figcaption>
    <div className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-2">
      <div className="relative h-48 w-14 text-right text-caption text-muted-foreground tabular-nums" aria-hidden="true">
        {scale.ticks.map(tick => <span key={tick} className="absolute right-0 -translate-y-1/2 whitespace-nowrap" style={{ top: `${(y(tick) / height) * 100}%` }}>{axis(tick)}</span>)}
      </div>
      <svg role="img" aria-label={summary} viewBox={`0 0 ${width} ${height}`} preserveAspectRatio="none" className="h-48 w-full overflow-visible">
        {scale.ticks.map(tick => <line key={tick} x1={0} x2={width} y1={y(tick)} y2={y(tick)} vectorEffect="non-scaling-stroke" strokeWidth={1}
          className={tick === 0 ? 'stroke-muted-foreground' : 'stroke-border'} />)}
        {bars.map((bar, index) => {
          const top = y(Math.max(bar.value, 0)), bottom = y(Math.min(bar.value, 0))
          return <rect key={bar.key} x={index * 10 + 1.5} width={7} y={top} height={Math.max(bottom - top, 0)} className={bar.value < 0 ? 'fill-destructive' : 'fill-primary'}>
            <title>{bar.label}: {format(bar.value)}</title>
          </rect>
        })}
      </svg>
      <span />
      <div className="mt-1.5 flex text-caption text-muted-foreground" aria-hidden="true">
        {bars.map((bar, index) => <span key={bar.key} className="min-w-0 flex-1 overflow-visible text-center whitespace-nowrap">{index % every === 0 ? bar.short : ''}</span>)}
      </div>
    </div>
    <p className="mt-3 flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
      <span aria-hidden="true" className="inline-block size-2.5 rounded-sm bg-primary" />{legend}
      {negativeLegend && values.some(value => value < 0) && <><span aria-hidden="true" className="ml-3 inline-block size-2.5 rounded-sm bg-destructive" />{negativeLegend}</>}
    </p>
  </figure>
}

export interface RankRow { key: string; label: ReactNode; detail?: string; value: number; action?: ReactNode }

/**
 * Horizontal bars for a ranking (one row per machine, product…): a real list whose text carries every value, the bar
 * only repeats it for the eye. Bar length is relative to the largest positive value; negative values show no bar.
 */
export function RankBars({ rows, label, format, note, empty }: { rows: RankRow[]; label: string; format: (value: number) => string; note?: string; empty: string }) {
  const max = Math.max(0, ...rows.map(row => row.value))
  if (!rows.length) return <p className="text-[13px] text-muted-foreground">{empty}{note ? ` ${note}` : ''}</p>
  return <div className="grid gap-2">
    <ol className="grid gap-2.5" aria-label={label}>
      {rows.map(row => <li key={row.key} data-rank-row className="grid gap-1">
        <div className="flex items-center gap-3 text-[13px]">
          <span className="min-w-0 flex-1 break-words">{row.label}</span>
          <span className="shrink-0 text-right tabular-nums">
            <span className={cn('font-semibold', row.value < 0 && 'text-destructive')}>{format(row.value)}</span>
            {row.detail && <span className="ml-2 text-xs text-muted-foreground">{row.detail}</span>}
          </span>
          {row.action}
        </div>
        <span aria-hidden="true" className="block h-2 overflow-hidden rounded-full bg-muted">
          <span className="block h-full rounded-full bg-primary" style={{ width: `${max > 0 && row.value > 0 ? Math.max(2, (row.value / max) * 100) : 0}%` }} />
        </span>
      </li>)}
    </ol>
    {note && <p className="text-xs text-muted-foreground">{note}</p>}
  </div>
}
