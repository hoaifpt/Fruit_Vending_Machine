// "Ghi nhớ đăng nhập": the account is filled in at the next sign-in; the session itself still ends with the tab.
// The email is kept in localStorage. The password is never stored by this web (any script on the page could read it):
// it is offered to the browser's password manager, which keeps it encrypted and fills it in.
const EMAIL_KEY = 'fruit-vending-login-email'

type PasswordCredentialClass = new (data: { id: string; password: string }) => Credential

/** Email of the last remembered sign-in, or ''. */
export function rememberedEmail(): string {
  try { return localStorage.getItem(EMAIL_KEY) ?? '' } catch { return '' }
}
/** Remembers the account that just signed in; null forgets the email. */
export function rememberAccount(account: { email: string; password: string } | null): void {
  try {
    if (account) localStorage.setItem(EMAIL_KEY, account.email)
    else localStorage.removeItem(EMAIL_KEY)
  } catch { /* storage blocked: nothing remembered */ }
  if (!account || typeof window === 'undefined') return
  // Chrome and Edge ask "Lưu mật khẩu?"; other browsers offer it by themselves from the form's autocomplete names.
  const PasswordCredential = (window as unknown as { PasswordCredential?: PasswordCredentialClass }).PasswordCredential
  if (!PasswordCredential) return
  try { void navigator.credentials.store(new PasswordCredential({ id: account.email, password: account.password })).catch(() => undefined) } catch { /* not allowed here */ }
}
