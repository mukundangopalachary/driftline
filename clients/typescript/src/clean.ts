/**
 * What may leave the process (decisions/0034). The server applies the same rules again and rejects anything else.
 */

const VERSION_SEGMENT = /^v\d{1,3}(alpha|beta)?\d{0,2}$/
const ACTION_SUFFIX = /^:[A-Za-z]{1,40}$/

/**
 * Query and fragment removed. A segment with a digit, or 20 or more characters, becomes `:id`. Version segments
 * (`v1`, `v1beta`) stay. A trailing `:action` stays, so `models/gemini-2.5-flash:generateContent` becomes
 * `models/:id:generateContent` and still matches the vendor's spec template.
 */
export function cleanPath(pathname: string): string {
  const bare = pathname.split(/[?#]/, 1)[0] ?? ''
  const cleaned = bare
    .split('/')
    .map((segment) => {
      if (segment === '' || segment === ':id' || VERSION_SEGMENT.test(segment)) return segment
      const colon = segment.indexOf(':')
      const name = colon > 0 ? segment.slice(0, colon) : segment
      const action = colon > 0 && ACTION_SUFFIX.test(segment.slice(colon)) ? segment.slice(colon) : ''
      if (action === '' && colon > 0) return ':id' // a colon part that is not a plain action word is dropped with the id
      if (name.length >= 20 || /\d/.test(name)) return ':id' + action
      return segment
    })
    .join('/')
  return cleaned === '' ? '/' : cleaned
}

export function statusClass(status: number): string {
  if (status >= 100 && status < 600) return `${Math.floor(status / 100)}xx`
  return 'other'
}

/** A header value kept as-is only when short and printable; otherwise dropped. */
export function safeText(value: string | null | undefined): string | null {
  if (!value || value.length > 100 || !/^[\x20-\x7e]*$/.test(value)) return null
  return value
}
