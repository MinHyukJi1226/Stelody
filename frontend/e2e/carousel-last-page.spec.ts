import { test, expect, makeSong, emptyPage } from './fixtures'

test('메인 곡은 중복 없이 실제 끝까지 이동하고 이전으로 돌아간다', async ({
  page,
  isMobile,
}) => {
  const songs = Array.from({ length: 8 }, (_, i) => makeSong(i + 1))
  await page.route('**/api/v1/songs?*', (route) =>
    route.fulfill({ json: { ...emptyPage, items: songs, totalCount: 8 } }),
  )
  await page.goto('/')
  const section = page.getByRole('region', { name: '최신 곡', exact: true })
  await expect(section.getByRole('link', { name: /상세 보기$/ })).toHaveCount(6)
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  if (!isMobile) {
    await section
      .getByRole('group', { name: '최신 곡 가로 스크롤' })
      .evaluate((el) => {
        el.addEventListener('scroll', () => {
          if (
            el.scrollLeft > 1 &&
            el.scrollLeft < el.scrollWidth - el.clientWidth - 1
          ) {
            ;(el as HTMLElement).dataset.intermediateScroll = 'true'
          }
        })
      })
  }
  await section
    .getByRole('button', { name: '최신 곡 다음 곡 보기', exact: true })
    .click()
  const names = songs
    .slice(isMobile ? 6 : 2)
    .map((song) => `${song.title} 상세 보기`)
  for (const name of names)
    await expect(section.getByRole('link', { name, exact: true })).toBeVisible()
  await expect(section.getByRole('link', { name: /상세 보기$/ })).toHaveCount(
    isMobile ? 2 : 6,
  )
  await expect(section.locator('article')).toHaveCount(8)
  if (!isMobile) {
    const scroll = section.getByRole('group', { name: '최신 곡 가로 스크롤' })
    await expect
      .poll(() => scroll.evaluate((el) => el.scrollLeft))
      .toBeGreaterThan(0)
    await expect(scroll).toHaveAttribute('data-intermediate-scroll', 'true')
    const distance = await scroll.evaluate(
      (el) => el.scrollLeft / el.clientWidth,
    )
    expect(distance).toBeLessThan(0.5)
  }
  await expect(
    section.getByRole('button', { name: '최신 곡 다음 곡 보기', exact: true }),
  ).toHaveCount(0)
  await section
    .getByRole('button', { name: '최신 곡 이전 곡 보기', exact: true })
    .click()
  await expect(
    section.getByRole('link', {
      name: `${songs[0]!.title} 상세 보기`,
      exact: true,
    }),
  ).toBeVisible()
})
