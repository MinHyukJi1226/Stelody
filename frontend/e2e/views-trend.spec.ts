import { test, expect } from './fixtures'
import { detail, song } from './song-detail-fixtures'

test('곡 상세에 조회수 통계를 표시하거나 요청하지 않는다', async ({ page }) => {
  const requests: string[] = []
  page.on('request', (request) => {
    if (/\/views(?:\?|$)/.test(request.url())) requests.push(request.url())
  })
  await page.route(`**/api/v1/songs/${song.id}`, (route) =>
    route.fulfill({
      json: {
        ...detail,
        song: { ...song, viewsObservedAt: '2026-10-07T12:00:00Z' },
      },
    }),
  )
  await page.goto(`/songs/${song.id}`)
  await expect(
    page.getByRole('heading', { name: song.title, exact: true }),
  ).toBeVisible()
  await expect(
    page.getByRole('region', { name: '조회수 추이', exact: true }),
  ).toHaveCount(0)
  await expect(page.getByRole('table', { name: '날짜별 데이터' })).toHaveCount(
    0,
  )
  await expect(
    page.getByText('총 조회수 124,800회', { exact: true }),
  ).toBeVisible()
  await expect(
    page.getByText('마지막 확인 2026. 10. 07. 21:00 KST', { exact: true }),
  ).toBeVisible()
  expect(requests).toEqual([])
})
