// Search terms, authentication parameters and private playlist IDs are not metrics.
export function sanitizeAnalyticsEvent<T extends { url: string }>(event: T): T {
  const url = new URL(event.url)
  url.search = ''
  url.hash = ''
  url.pathname = url.pathname.replace(
    /^(\/library\/playlists\/)(?!new(?:\/|$))[^/]+/,
    '$1:playlistId',
  )
  return { ...event, url: url.toString() }
}
