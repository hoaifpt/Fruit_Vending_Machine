import { useEffect } from 'react'
import { api, markBackground } from '../api/client.ts'
import { CLOSE_PASSWORD_CHANGE, configuredRealtimeAddress, createRealtime } from '../api/realtime.ts'
import { freshAccessToken, getSession, isPasswordChangeRequired, requirePasswordChange, subscribeSession } from '../api/session.ts'
import { emitLive, setLiveStatus } from './live.ts'

/**
 * The management app's one connection to the realtime channel, for as long as someone is signed in: AUTH again whenever the
 * access token was refreshed, a new connection when another account signs in. Messages go to the screens through live.ts.
 */
export function useRealtime(): void {
  useEffect(() => {
    const url = configuredRealtimeAddress()
    if (!url) return
    const connection = createRealtime({
      url,
      credential: async () => {
        if (isPasswordChangeRequired()) return null
        const accessToken = await freshAccessToken()
        return accessToken ? { accessToken } : null
      },
      onReady: () => emitLive({ type: 'resync' }),
      onChange: change => emitLive({ type: 'changed', change }),
      onRefused: async code => {
        if (code === CLOSE_PASSWORD_CHANGE) { requirePasswordChange(); return false }
        // An authenticated call finds out why: a refused session is refreshed, or ends there (client.ts), also when the account
        // signed in elsewhere (reason SESSION_REPLACED).
        await api.get('/auth/me', undefined, markBackground(new AbortController().signal)).catch(() => undefined)
        return !!getSession()
      },
      onStatus: setLiveStatus,
    })
    const holder = () => {
      const session = getSession()
      return session && !isPasswordChangeRequired() ? { user: session.user.id, token: session.token } : null
    }
    let held = holder()
    const follow = () => {
      const next = holder()
      if (next?.user === held?.user && next?.token === held?.token) return
      const sameUser = !!next && next.user === held?.user
      held = next
      if (!sameUser) connection.disconnect()
      if (next) connection.authenticate()
    }
    const offline = () => connection.disconnect()
    const online = () => { if (held) connection.authenticate() }
    const stop = subscribeSession(follow)
    window.addEventListener('offline', offline)
    window.addEventListener('online', online)
    if (held) connection.authenticate()
    return () => {
      stop(); connection.dispose()
      window.removeEventListener('offline', offline)
      window.removeEventListener('online', online)
    }
  }, [])
}
