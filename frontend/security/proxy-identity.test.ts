import { createHmac } from 'node:crypto'
import { afterEach, describe, expect, it, vi } from 'vitest'
import middleware, { identityHeadersFor } from '../middleware'

const key = Buffer.alloc(32, 7).toString('base64')
const request = (ip = '203.0.113.7') =>
  new Request('https://stelody.fans/api/v1/songs?size=20', {
    headers: {
      'x-vercel-forwarded-for': ip,
      'x-forwarded-for': '192.0.2.1',
      'x-stelody-client-ip': '192.0.2.2',
      'x-stelody-client-signature': 'forged',
    },
  })

describe('trusted proxy identity', () => {
  afterEach(() => vi.unstubAllEnvs())
  it('returns the ordinary problem contract without a configured runtime key', async () => {
    vi.stubEnv('PROXY_IDENTITY_SECRET', '')
    const response = await middleware(request())
    expect(response.status).toBe(503)
    expect(response.headers.get('content-type')).toBe(
      'application/problem+json',
    )
    expect(response.headers.get('cache-control')).toBe('no-store')
    expect(response.headers.get('retry-after')).toBe('60')
    const body = await response.json()
    expect(body).toMatchObject({
      code: 'PROXY_IDENTITY_UNAVAILABLE',
      fieldErrors: [],
    })
    expect(JSON.stringify(body)).not.toContain('forged')
  })
  it('overwrites attacker identity headers and signs only the platform IP', async () => {
    const headers = await identityHeadersFor(request(), key, 1796169600)
    expect(headers.get('x-stelody-client-ip')).toBe('203.0.113.7')
    expect(headers.get('x-stelody-client-signature')).toBe(
      createHmac('sha256', Buffer.from(key, 'base64'))
        .update('v1\n1796169600\n203.0.113.7\nGET\n/api/v1/songs')
        .digest('hex'),
    )
  })
  it.each(['evil.test', '127.0.0.1, 192.0.2.1', '999.0.0.1', 'fe80::1%lo0'])(
    'rejects invalid platform IP %s',
    async (ip) => {
      await expect(identityHeadersFor(request(ip), key)).rejects.toThrow()
    },
  )
  it('fails closed without a valid key', async () => {
    await expect(identityHeadersFor(request(), '')).rejects.toThrow()
  })
  it('does not require a signing key for OAuth callbacks', async () => {
    const response = await middleware(
      new Request('https://stelody.fans/api/v1/auth/callback/google'),
    )
    expect(response.headers.get('x-middleware-next')).toBe('1')
  })
})
