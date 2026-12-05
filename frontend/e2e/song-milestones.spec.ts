import { test, expect } from './fixtures'
import { detail, song } from './song-detail-fixtures'
const history = (
  items: { target: number; detectedAt: string }[],
  more = false,
) => ({
  songId: song.id,
  videoId: detail.representativeVideo.id,
  youtubeId: detail.representativeVideo.youtubeId,
  retentionMonths: 36,
  checkedAt: '2026-12-02T12:00:00Z',
  items,
  hasNext: more,
  nextCursor: more ? 'next+/=' : null,
})
test.beforeEach(async ({ page }) => {
  await page.route(`**/api/v1/songs/${song.id}`, (r) =>
    r.fulfill({ json: detail }),
  )
})
test('기록은 펼칠 때 조회하고 서버 순서·확인일 간격과 커서를 유지한다', async ({
  page,
}) => {
  const cursors: (string | null)[] = []
  await page.route(`**/api/v1/songs/${song.id}/milestones?*`, (r) => {
    const cursor = new URL(r.request().url()).searchParams.get('cursor')
    cursors.push(cursor)
    return r.fulfill({
      json: cursor
        ? history([{ target: 100000, detectedAt: '2026-09-10T12:00:00Z' }])
        : history(
            [
              { target: 300000, detectedAt: '2026-10-18T12:00:00Z' },
              { target: 200000, detectedAt: '2026-09-25T12:00:00Z' },
            ],
            true,
          ),
    })
  })
  await page.goto(`/songs/${song.id}`)
  await expect(
    page.getByText('현재 조회수 124,800회', { exact: true }),
  ).toBeVisible()
  await expect(page.getByRole('progressbar')).toHaveAttribute(
    'aria-valuemin',
    '100000',
  )
  await expect(page.getByRole('progressbar').locator('div')).toHaveAttribute(
    'style',
    /24\.8%/,
  )
  expect(cursors).toEqual([])
  await expect(page.getByRole('progressbar')).toHaveAttribute(
    'aria-valuemax',
    '200000',
  )
  await page.getByRole('button', { name: '달성 기록 펼치기' }).click()
  await expect(page.getByText('+ 23일', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '더 보기', exact: true }).click()
  await expect(page.getByText('+ 15일', { exact: true })).toBeVisible()
  expect(cursors).toEqual([null, 'next+/='])
  await page.getByRole('button', { name: '달성 기록 접기' }).click()
  await expect(page.getByText('+ 23일', { exact: true })).toBeHidden()
})
test('오류를 빈 기록으로 처리하지 않고 재시도로 복구한다', async ({ page }) => {
  let fail = true
  await page.route(`**/api/v1/songs/${song.id}/milestones?*`, (r) =>
    fail
      ? r.fulfill({ status: 500, json: { code: 'DB_UNAVAILABLE' } })
      : r.fulfill({ json: history([]) }),
  )
  await page.goto(`/songs/${song.id}`)
  await page.getByRole('button', { name: '달성 기록 펼치기' }).click()
  await expect(
    page.getByText('달성 기록을 불러오지 못했습니다.', { exact: false }),
  ).toBeVisible()
  await expect(page.getByText('아직 확인된 달성 기록이 없습니다.')).toHaveCount(
    0,
  )
  fail = false
  await page.getByRole('button', { name: '다시 시도', exact: true }).click()
  await expect(
    page.getByText('아직 확인된 달성 기록이 없습니다.'),
  ).toBeVisible()
})
test('대표 영상이 다른 기록은 숨기고 처음부터 다시 확인한다', async ({
  page,
}) => {
  let invalid = true
  await page.route(`**/api/v1/songs/${song.id}/milestones?*`, (r) =>
    r.fulfill({
      json: {
        ...history([{ target: 100000, detectedAt: '2026-10-01T12:00:00Z' }]),
        videoId: invalid ? 'other-video' : detail.representativeVideo.id,
      },
    }),
  )
  await page.goto(`/songs/${song.id}`)
  await page.getByRole('button', { name: '달성 기록 펼치기' }).click()
  await expect(
    page.getByText('대표 영상이 변경되었습니다.', { exact: false }),
  ).toBeVisible()
  await expect(page.getByText('10만 회 달성', { exact: true })).toHaveCount(0)
  invalid = false
  await page.getByRole('button', { name: '다시 확인', exact: true }).click()
  await expect(page.getByText('10만 회 달성', { exact: true })).toBeVisible()
})
