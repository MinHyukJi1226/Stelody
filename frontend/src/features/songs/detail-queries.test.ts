import { it, expect } from 'vitest'
import { http, HttpResponse } from 'msw'
import { server } from '@/test/server'
import { createQueryClient } from '@/app/query-client'
import { songDetailOptions } from './detail-queries'

const id = '00000000-0000-4000-8000-000000000001'
it('영상 ID는 공개 연결 조회로 보내고 곡 UUID는 그대로 유지한다', async () => {
  const youtubeId = 'aB12cd-E_34'
  const calls: string[] = []
  server.use(
    http.get('*/api/v1/songs/by-youtube/:youtubeId', ({ request, params }) => {
      calls.push(new URL(request.url).pathname)
      return HttpResponse.json({ song: { id, youtubeId: params.youtubeId } })
    }),
  )
  const client = createQueryClient()
  try {
    const result = await client.fetchQuery(songDetailOptions(youtubeId))
    expect(result.song.id).toBe(id)
    expect(result.song.youtubeId).toBe(youtubeId)
    expect(calls).toEqual([`/api/v1/songs/by-youtube/${youtubeId}`])
  } finally {
    client.clear()
  }
})

it('곡 상세 조회를 취소하면 서버 요청에 중단 신호를 전달한다', async () => {
  let started!: () => void
  const requested = new Promise<void>((resolve) => {
    started = resolve
  })
  let aborted!: () => void
  const cancelled = new Promise<void>((resolve) => {
    aborted = resolve
  })
  server.use(
    http.get('*/api/v1/songs/:id', async ({ request }) => {
      request.signal.addEventListener('abort', aborted, { once: true })
      started()
      await cancelled
      return HttpResponse.json({})
    }),
  )
  const client = createQueryClient()
  try {
    const options = songDetailOptions(id)
    const fetch = client.fetchQuery(options).catch(() => undefined)
    await requested
    await client.cancelQueries({ queryKey: options.queryKey, exact: true })
    await cancelled
    await fetch
  } finally {
    client.clear()
  }
})
