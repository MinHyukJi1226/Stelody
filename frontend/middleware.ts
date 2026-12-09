import { next } from '@vercel/functions'

export const config = { matcher: '/api/:path*' }

const identityHeaders = [
  'x-stelody-client-ip',
  'x-stelody-client-time',
  'x-stelody-client-signature',
] as const

function limited(rawPath: string) {
  let path: string
  try {
    path = decodeURIComponent(rawPath)
  } catch {
    return false
  }
  return (
    /^\/api\/v1\/auth\/(csrf|google|authorize\/google)$/.test(path) ||
    /^\/api\/v1\/(songs|members)$/.test(path) ||
    /^\/api\/v1\/songs\/(groups|trending|milestones|upcoming|recommendations|years)$/.test(
      path,
    ) ||
    /^\/api\/v1\/(members|songs\/groups)\/[^/]+\/songs$/.test(path)
  )
}

function numericIp(raw: string | null): string {
  if (!raw || raw.length > 45 || !/^[0-9a-fA-F:.]+$/.test(raw))
    throw new Error('Invalid IP')
  if (raw.includes(':')) {
    return new URL(`http://[${raw}]/`).hostname.slice(1, -1)
  }
  if (
    !/^(0|[1-9][0-9]{0,2})(\.(0|[1-9][0-9]{0,2})){3}$/.test(raw) ||
    raw.split('.').some((part) => Number(part) > 255)
  )
    throw new Error('Invalid IP')
  return raw
}

type IdentityStage =
  | 'ENV_MISSING'
  | 'KEY_BASE64'
  | 'KEY_LENGTH'
  | 'PLATFORM_IP_MISSING'
  | 'PLATFORM_IP_INVALID'
  | 'HMAC_IMPORT'
  | 'HMAC_SIGN'
  | 'REQUEST_HEADERS'
  | 'NEXT'
  | 'UNEXPECTED'

class IdentityFailure extends Error {
  constructor(readonly stage: IdentityStage) {
    super(stage)
  }
}

async function atStage<T>(
  stage: IdentityStage,
  operation: () => T | Promise<T>,
) {
  try {
    return await operation()
  } catch {
    // Discard the original exception: it may contain request or secret values.
    throw new IdentityFailure(stage)
  }
}

// Only called at Vercel ingress, where Vercel overwrites the client IP header.
// The shared key is a server runtime variable, never a VITE_* build variable.
export async function identityHeadersFor(
  request: Request,
  encodedKey: string,
  now = Math.floor(Date.now() / 1000),
): Promise<Headers> {
  if (!encodedKey) throw new IdentityFailure('ENV_MISSING')
  const bytes = await atStage('KEY_BASE64', () =>
    Uint8Array.from(atob(encodedKey), (c) => c.charCodeAt(0)),
  )
  if (bytes.length !== 32) throw new IdentityFailure('KEY_LENGTH')
  const rawIp = request.headers.get('x-vercel-forwarded-for')
  if (!rawIp) throw new IdentityFailure('PLATFORM_IP_MISSING')
  const ip = await atStage('PLATFORM_IP_INVALID', () => numericIp(rawIp))
  const key = await atStage('HMAC_IMPORT', () =>
    crypto.subtle.importKey(
      'raw',
      bytes,
      { name: 'HMAC', hash: 'SHA-256' },
      false,
      ['sign'],
    ),
  )
  const timestamp = String(now)
  const message = `v1\n${timestamp}\n${ip}\n${request.method}\n${new URL(request.url).pathname}`
  const signature = await atStage('HMAC_SIGN', () =>
    crypto.subtle.sign('HMAC', key, new TextEncoder().encode(message)),
  )
  return atStage('REQUEST_HEADERS', () => {
    const headers = new Headers(request.headers)
    for (const name of identityHeaders) headers.delete(name)
    headers.set(identityHeaders[0], ip)
    headers.set(identityHeaders[1], timestamp)
    headers.set(
      identityHeaders[2],
      Array.from(new Uint8Array(signature), (b) =>
        b.toString(16).padStart(2, '0'),
      ).join(''),
    )
    return headers
  })
}

export default async function middleware(request: Request): Promise<Response> {
  if (request.method !== 'GET' || !limited(new URL(request.url).pathname)) {
    const headers = new Headers(request.headers)
    for (const name of identityHeaders) headers.delete(name)
    return next({ request: { headers } })
  }
  try {
    const headers = await identityHeadersFor(
      request,
      process.env.PROXY_IDENTITY_SECRET ?? '',
    )
    return await atStage('NEXT', () => next({ request: { headers } }))
  } catch (error) {
    const stage = error instanceof IdentityFailure ? error.stage : 'UNEXPECTED'
    // Log only a fixed code. Never log errors, headers, IPs, keys or signatures.
    console.error(`PROXY_IDENTITY_${stage}`)
    return Response.json(
      {
        type: 'about:blank',
        title: '요청 출처를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요',
        status: 503,
        code: 'PROXY_IDENTITY_UNAVAILABLE',
        stageCode: `PROXY_IDENTITY_${stage}`,
        instance: new URL(request.url).pathname,
        traceId: crypto.randomUUID(),
        fieldErrors: [],
      },
      {
        status: 503,
        headers: {
          'Content-Type': 'application/problem+json',
          'Cache-Control': 'no-store',
          'Retry-After': '60',
          'Referrer-Policy': 'no-referrer',
          'X-Content-Type-Options': 'nosniff',
        },
      },
    )
  }
}
