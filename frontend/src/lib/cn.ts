import { clsx } from 'clsx'
import type { ClassValue } from 'clsx'
import { extendTailwindMerge } from 'tailwind-merge'

// Sizes and radii of styles/app.css that Tailwind does not ship: without this, twMerge reads `text-caption` as a text
// colour and drops it (or the colour next to it).
const twMerge = extendTailwindMerge({ extend: { theme: { text: ['caption'], radius: ['card', 'panel'], shadow: ['card', 'card-hover', 'dialog'] } } })

/** Joins class names and lets later Tailwind utilities override earlier ones (shadcn/ui convention). */
export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs))
}
