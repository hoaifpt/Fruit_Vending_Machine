// Files outside apps/web that some tests compare against (api-contract/api.yaml, backend enums, docs/*.md, firmware).
// The web app also lives in a standalone repo without them: there those checks are skipped with a reason, never relaxed.
// FV_NO_MONOREPO=1 simulates the standalone repo inside the monorepo.
import { existsSync, readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

/** apps/web (or the root of the standalone repo), with a trailing separator. */
export const WEB_ROOT = fileURLToPath(new URL('../', import.meta.url))

/** A file of apps/web, from the web root whatever the repo layout. */
export const webFile = rel => join(WEB_ROOT, rel)

function findMonorepoRoot() {
  if (process.env.FV_NO_MONOREPO === '1') return null
  let dir = dirname(WEB_ROOT)
  for (;;) {
    if (existsSync(join(dir, 'api-contract')) && existsSync(join(dir, 'backend'))) return dir
    const parent = dirname(dir)
    if (parent === dir) return null
    dir = parent
  }
}

/** Root of the FreshVend monorepo (the parent holding api-contract/ and backend/), or null. */
export const MONOREPO_ROOT = findMonorepoRoot()
export const HAS_MONOREPO = MONOREPO_ROOT !== null

/** Absolute path of a monorepo file (relative to its root), or null when there is no monorepo or no such file. */
export function monorepoFile(rel) {
  if (!MONOREPO_ROOT) return null
  const path = join(MONOREPO_ROOT, rel)
  return existsSync(path) ? path : null
}

/**
 * Text of a monorepo file; null when there is no monorepo (the caller's test is skipped then). Inside the monorepo a
 * missing file still throws ENOENT, so a moved contract or enum fails the test instead of passing quietly.
 */
export function readMonorepoFile(rel) {
  if (!MONOREPO_ROOT) return null
  return readFileSync(join(MONOREPO_ROOT, rel), 'utf8')
}

/**
 * Test options that skip the test unless every monorepo file is there, e.g. `test(name, needsMonorepo('api-contract/api.yaml'), fn)`.
 * In the monorepo a missing file is not skipped: the test runs and fails on it, as before.
 */
export function needsMonorepo(...rels) {
  if (HAS_MONOREPO) return { skip: false }
  return { skip: `cần monorepo: ${rels.join(', ')}` }
}
