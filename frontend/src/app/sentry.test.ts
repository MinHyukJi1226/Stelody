import { describe, expect, it } from 'vitest'
import { sanitizeErrorEvent } from './sentry'

describe('Sentry privacy filter', () => {
  it('removes user details, request secrets and breadcrumbs while retaining the stack', () => {
    const event = sanitizeErrorEvent({
      type: undefined,
      user: { email: 'private@example.com' },
      extra: { token: 'secret' },
      breadcrumbs: [{ message: 'private search' }],
      request: {
        url: 'https://stelody.fans/library/playlists/private?token=secret#value',
        headers: { Authorization: 'secret' },
        data: 'private body',
      },
      exception: {
        values: [
          {
            type: 'TypeError',
            value: 'Cannot read properties of undefined',
            stacktrace: { frames: [{ filename: 'app.js', lineno: 42 }] },
          },
        ],
      },
    })
    expect(event.user).toBeUndefined()
    expect(event.extra).toBeUndefined()
    expect(event.breadcrumbs).toBeUndefined()
    expect(event.request).toEqual({
      url: 'https://stelody.fans/library/playlists/:playlistId',
    })
    expect(event.exception?.values?.[0]?.stacktrace?.frames?.[0]?.lineno).toBe(
      42,
    )
  })
})

it('keeps search terms and error locations while filtering secrets in errors and URLs', () => {
  const event = sanitizeErrorEvent({
    type: undefined,
    message: '출항 검색 실패 private@example.com token=secret',
    request: { url: 'https://stelody.fans/search?q=출항&token=secret#private' },
    exception: {
      values: [
        {
          type: 'TypeError',
          value: 'Authorization: Bearer secret',
          stacktrace: {
            frames: [
              {
                filename: 'https://stelody.fans/assets/app.js?token=secret',
                abs_path: 'https://stelody.fans/assets/app.js#private',
                lineno: 42,
                colno: 9,
                function: 'renderSearch',
              },
            ],
          },
        },
      ],
    },
  })
  expect(event.message).toContain('출항 검색 실패')
  expect(new URL(event.request!.url!).searchParams.get('q')).toBe('출항')
  expect(JSON.stringify(event)).not.toContain('secret')
  expect(JSON.stringify(event)).not.toContain('private')
  expect(event.exception!.values![0]!.stacktrace!.frames![0]).toEqual({
    filename: 'https://stelody.fans/assets/app.js',
    abs_path: 'https://stelody.fans/assets/app.js',
    lineno: 42,
    colno: 9,
    function: 'renderSearch',
  })
})
it('filters sensitive text inside an encoded search query', () => {
  const event = sanitizeErrorEvent({
    type: undefined,
    request: {
      url: 'https://stelody.fans/search?q=private%40example.com%20token%3Dsecret',
    },
  })
  const query = new URL(event.request!.url!).searchParams.get('q')!
  expect(query).not.toContain('private@example.com')
  expect(query).not.toContain('secret')
})
