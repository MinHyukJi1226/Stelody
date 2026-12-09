const FILTERED = '[Filtered]'

function redactSecrets(text: string): string {
  return text
    .replace(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/gi, FILTERED)
    .replace(/\bBearer\s+[^\s,"'\]}]+/gi, `Bearer ${FILTERED}`)
    .replace(/\b(?:sntrys_|sntryu_)[A-Za-z0-9_+/=.-]+/g, FILTERED)
    .replace(/\beyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\b/g, FILTERED)
    .replace(
      /(["']?\b(?:authorization|cookie|password|access[_-]?token|refresh[_-]?token|id[_-]?token|token|api[_-]?key|secret|code)\b["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;&}\]]+)/gi,
      `$1${FILTERED}`,
    )
}

export function sanitizeErrorUrl(address: string): string {
  try {
    const absolute = /^https?:\/\//i.test(address)
    const url = new URL(address, 'https://stelody.fans')
    const query = url.pathname === '/search' ? url.searchParams.get('q') : null
    url.username = ''
    url.password = ''
    url.hash = ''
    url.search = ''
    if (query) url.searchParams.set('q', redactSecrets(query))
    url.pathname = url.pathname.replace(
      /^(\/library\/playlists\/)(?!new(?:\/|$))[^/]+/,
      '$1:playlistId',
    )
    return absolute ? url.toString() : url.pathname + url.search
  } catch {
    return redactSecrets(address.split(/[?#]/)[0] ?? '')
  }
}

export function sanitizeErrorText(text: string): string {
  return redactSecrets(
    text.replace(
      /https?:\/\/[^\s<>"'`)\]}]+|\/[\w/.%-]+\?[^\s<>"'`)\]}]*/gi,
      (address) => {
        const position = address.match(/:\d+(?::\d+)?$/)?.[0] ?? ''
        return (
          sanitizeErrorUrl(
            position ? address.slice(0, -position.length) : address,
          ) + position
        )
      },
    ),
  )
}

// Inspect strings in exception chains and stack addresses, not just event.message.
export function sanitizeErrorStrings<T>(value: T): T {
  if (typeof value === 'string') return sanitizeErrorText(value) as T
  if (Array.isArray(value)) return value.map(sanitizeErrorStrings) as T
  if (value && typeof value === 'object') {
    return Object.fromEntries(
      Object.entries(value).map(([key, entry]) => [
        key,
        sanitizeErrorStrings(entry),
      ]),
    ) as T
  }
  return value
}
