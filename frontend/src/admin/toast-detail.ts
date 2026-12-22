/** The toast under "Đã <label>": the dialog title without the label it repeats or its question mark ("Mở bán lại lô X" → "Lô X"). */
export function toastDetail(description: string | null | undefined, title: string, label = '') {
  if (description !== undefined) return description ? { description } : undefined
  const text = title.trim()
  const verb = label.trim().toLowerCase()
  if (verb && text.toLowerCase().startsWith(verb)) {
    const rest = text.slice(verb.length).replace(/\?$/, '').trim()
    return rest ? { description: rest.charAt(0).toUpperCase() + rest.slice(1) } : undefined
  }
  return text.endsWith('?') ? undefined : { description: text }
}
