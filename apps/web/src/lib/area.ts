/**
 * Area of the management app in the address bar: staff (field work) see `/staff/...`, everyone else `/admin/...`.
 * Inside the app every path stays `/admin/...` (routes, links, redirects): `publicPath` turns an app path into the URL
 * shown for the current area and `appPath` turns a URL of either area back into the app path. AdminApp sets the area
 * from the signed-in account.
 */
export type Area = '/admin' | '/staff'
let area: Area = '/admin'
export function setArea(next: Area) { area = next }
export function currentArea(): Area { return area }
const ADMIN_PREFIX = /^\/admin(?=[/?#]|$)/
const STAFF_PREFIX = /^\/staff(?=[/?#]|$)/
export function publicPath(to: string): string { return area === '/staff' ? to.replace(ADMIN_PREFIX, '/staff') : to }
export function appPath(path: string): string { return path.replace(STAFF_PREFIX, '/admin') }
/** Area of a URL path (`/admin...` or `/staff...`), undefined for any other page. */
export function areaOf(path: string): Area | undefined {
  return ADMIN_PREFIX.test(path) ? '/admin' : STAFF_PREFIX.test(path) ? '/staff' : undefined
}
