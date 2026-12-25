import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import './styles/app.css'
import './index.css'
import App from './App.tsx'
import { resolvePage } from './routing.ts'

// Must finish before the first render so no request reaches the network. Without VITE_API_MOCK this block is dropped from the bundle.
if (import.meta.env.VITE_API_MOCK) {
  const { installMock } = await import('./api/mock/index.ts')
  await installMock(import.meta.env.VITE_API_MOCK)
}

// The session of another open tab is taken before the management screens or the login form show; a kiosk never takes one.
const page = resolvePage(window.location.pathname)
if (page !== 'purchase') {
  const adopted = import('./api/session.ts').then(session => session.adoptSession()).catch(() => undefined)
  if (page === 'admin' || page === 'login') await adopted
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
