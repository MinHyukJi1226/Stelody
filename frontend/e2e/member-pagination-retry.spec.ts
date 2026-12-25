import { test, expect, emptyPage } from './fixtures'
import { member, memberDetail, memberSong } from './member-fixtures'

test('여러 페이지 이동 중 실패하면 원래 목표까지 다시 요청한다', async ({
  page,
}) => {
  let fail = true
  const cursors: (string | null)[] = []
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({ json: memberDetail }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) => {
    const params = new URL(route.request().url()).searchParams
    if (params.get('size') !== '10') return route.fulfill({ json: emptyPage })
    const cursor = params.get('cursor')
    cursors.push(cursor)
    const index = cursor === null ? 0 : Number(cursor)
    if (index === 2 && fail)
      return route.fulfill({
        status: 503,
        json: { code: 'SERVICE_UNAVAILABLE' },
      })
    return route.fulfill({
      json: {
        items: Array.from({ length: 10 }, (_, i) =>
          memberSong(index * 10 + i + 1),
        ),
        totalCount: 50,
        hasNext: index < 4,
        nextCursor: index < 4 ? String(index + 1) : null,
      },
    })
  })
  await page.goto(`/members/${member.id}`)
  const list = page.getByRole('region', { name: '멤버 곡 목록', exact: true })
  await expect(list.getByRole('status')).toHaveText('1–10 / 전체 50곡')
  await list.getByRole('button', { name: '5 페이지', exact: true }).click()
  await expect(list.getByText('노래를 더 불러오지 못했습니다')).toBeVisible()
  await expect(
    list.getByRole('button', { name: '1 페이지', exact: true }),
  ).toHaveAttribute('aria-current', 'page')
  const beforeRetry = cursors.length
  fail = false
  await list.getByRole('button', { name: '다시 시도', exact: true }).click()
  await expect(list.getByText('노래를 더 불러오지 못했습니다')).toHaveCount(0)
  await expect(list.getByRole('status')).toHaveText('41–50 / 전체 50곡')
  expect(cursors.slice(beforeRetry)).toEqual(['2', '3', '4'])
  await expect(
    list.getByRole('button', { name: '5 페이지', exact: true }),
  ).toHaveAttribute('aria-current', 'page')
  await list.getByRole('button', { name: '2 페이지', exact: true }).click()
  await expect(list.getByRole('status')).toHaveText('11–20 / 전체 50곡')
  expect(cursors).toHaveLength(beforeRetry + 3)
})
