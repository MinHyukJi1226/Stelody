import * as Sentry from '@sentry/react'
import { sanitizeErrorStrings, sanitizeErrorUrl } from './error-privacy'

export function sanitizeErrorEvent(
  event: Sentry.ErrorEvent,
): Sentry.ErrorEvent {
  delete event.user
  delete event.extra
  delete event.breadcrumbs
  if (event.request) {
    event.request = event.request.url
      ? { url: sanitizeErrorUrl(event.request.url) }
      : {}
  }
  return sanitizeErrorStrings(event)
}

if (import.meta.env.PROD && import.meta.env.VITE_SENTRY_DSN) {
  Sentry.init({
    dsn: import.meta.env.VITE_SENTRY_DSN,
    environment: import.meta.env.VITE_VERCEL_ENV ?? 'production',
    release: import.meta.env.VITE_VERCEL_GIT_COMMIT_SHA,
    dataCollection: {
      userInfo: false,
      cookies: false,
      httpHeaders: false,
      httpBodies: [],
      urlQueryParams: { allow: ['q'] },
    },
    integrations: (defaults) =>
      defaults.filter((item) => item.name !== 'Breadcrumbs'),
    beforeSend: sanitizeErrorEvent,
  })
}
