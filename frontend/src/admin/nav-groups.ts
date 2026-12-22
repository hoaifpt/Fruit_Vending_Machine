// Groups of the sidebar that can be folded (UX: fewer items in sight). Which groups are folded is a per-browser
// preference kept in localStorage; the group of the current page always shows, so the open page is never hidden.
// Pure rules here, unit-tested in tests/nav-groups.test.mjs.

export const FOLDED_KEY = 'admin.nav.folded'

/** Folded group names from the stored value; anything unreadable means none. */
export function parseFolded(raw: string | null | undefined): string[] {
  try {
    const value: unknown = JSON.parse(raw ?? '[]')
    return Array.isArray(value) ? value.filter((item): item is string => typeof item === 'string') : []
  } catch {
    return []
  }
}
/** The folded list after clicking a group's header. */
export function toggleFolded(folded: readonly string[], group: string): string[] {
  return folded.includes(group) ? folded.filter(item => item !== group) : [...folded, group]
}
/** Whether a group shows its items: not folded, or it holds the current page. */
export function groupOpen(group: string, folded: readonly string[], currentGroup: string | undefined): boolean {
  return group === currentGroup || !folded.includes(group)
}

export function readFolded(): string[] {
  try { return parseFolded(localStorage.getItem(FOLDED_KEY)) } catch { return [] }
}
export function storeFolded(folded: readonly string[]): void {
  try { localStorage.setItem(FOLDED_KEY, JSON.stringify(folded)) } catch { /* storage blocked: keep it for this tab */ }
}
