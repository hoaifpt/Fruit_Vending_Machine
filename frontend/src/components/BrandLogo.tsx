import logoDark from '../assets/logo-dark.webp'
import logoLight from '../assets/logo-light.webp'
import markDark from '../assets/logo-mark-dark.webp'
import markLight from '../assets/logo-mark-light.webp'
import { cn } from '../lib/cn'

export const BRAND_NAME = 'FreshVend'
const FILES = {
  full: { light: logoLight, dark: logoDark, width: 523, height: 168 },
  mark: { light: markLight, dark: markDark, width: 128, height: 144 },
}

/**
 * The FreshVend logo on a transparent background. `on` is the surface behind it: 'theme' follows light / dark, the other
 * two are for screens with one fixed look (landing, kiosk). Set the height in className; the width follows.
 */
export function BrandLogo({ shape = 'full', on = 'theme', className }: { shape?: 'full' | 'mark'; on?: 'theme' | 'light' | 'dark'; className?: string }) {
  const { light, dark, width, height } = FILES[shape]
  const image = (src: string, extra?: string) => <img src={src} width={width} height={height} alt={BRAND_NAME} draggable={false} className={cn('block w-auto max-w-none shrink-0', className, extra)} />
  if (on !== 'theme') return image(on === 'light' ? light : dark)
  return <>{image(light, 'dark:hidden')}{image(dark, 'hidden dark:block')}</>
}
