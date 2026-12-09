import { describe, expect, it } from 'vitest'
import { sanitizeAnalyticsEvent } from './web-analytics'

describe('analytics URL privacy', () => {
  it('removes search terms, tokens and fragments', () => {
    expect(
      sanitizeAnalyticsEvent({
        type: 'pageview',
        url: 'https://stelody.fans/search?q=private&token=secret#value',
      })?.url,
    ).toBe('https://stelody.fans/search')
  })
  it('groups private playlist IDs while retaining the page type', () => {
    expect(
      sanitizeAnalyticsEvent({
        type: 'pageview',
        url: 'https://stelody.fans/library/playlists/private-id/edit',
      })?.url,
    ).toBe('https://stelody.fans/library/playlists/:playlistId/edit')
    expect(
      sanitizeAnalyticsEvent({
        type: 'pageview',
        url: 'https://stelody.fans/library/playlists/new',
      })?.url,
    ).toBe('https://stelody.fans/library/playlists/new')
  })
  it('retains public song URLs', () => {
    expect(
      sanitizeAnalyticsEvent({
        type: 'pageview',
        url: 'https://stelody.fans/songs/video-id',
      })?.url,
    ).toBe('https://stelody.fans/songs/video-id')
  })
})
