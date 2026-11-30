import { test, expect, makeSong, emptyPage } from './fixtures'
import { member, memberDetail } from './member-fixtures'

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

test('멤버 곡 추가 조회가 끝나면 남은 수만큼만 새 곡을 표시한다', async ({
  page,
  isMobile,
}) => {
  const size = isMobile ? 2 : 6
  const songs = Array.from({ length: size + 1 }, (_, i) => makeSong(i + 1))
  let loads = 0
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({ json: memberDetail }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) => {
    const cursor = new URL(route.request().url()).searchParams.get('cursor')
    if (cursor) loads++
    return route.fulfill({
      json: {
        ...emptyPage,
        items: cursor ? songs.slice(size) : songs.slice(0, size),
        hasNext: !cursor,
        nextCursor: cursor ? null : 'next',
        totalCount: songs.length,
      },
    })
  })
  await page.goto(`/members/${member.id}`)
  const section = page.getByRole('region', {
    name: '전체 곡 목록',
    exact: true,
  })
  await section
    .getByRole('button', { name: '전체 다음 곡 보기', exact: true })
    .click()
  await expect(section.getByRole('link', { name: /상세 보기$/ })).toHaveCount(
    size,
  )
  await expect(
    section.getByRole('link', {
      name: `${songs.at(-1)!.title} 상세 보기`,
      exact: true,
    }),
  ).toBeVisible()
  await expect(
    section.getByRole('link', {
      name: `${songs[0]!.title} 상세 보기`,
      exact: true,
    }),
  ).toHaveCount(0)
  expect(loads).toBeGreaterThan(0)
  await expect(
    section.getByRole('button', { name: '전체 다음 곡 보기', exact: true }),
  ).toHaveCount(0)
})

test('방향을 바꿔도 한 화면씩 이동하고 양쪽 끝에서만 이동 거리를 줄인다', async ({
  page,
  isMobile,
}) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const size = isMobile ? 2 : 6
  const songs = Array.from({ length: size * 3 + 1 }, (_, i) => makeSong(i + 1))
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({ json: memberDetail }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) =>
    route.fulfill({
      json: { ...emptyPage, items: songs, totalCount: songs.length },
    }),
  )
  await page.goto(`/members/${member.id}`)
  const section = page.getByRole('region', {
    name: '전체 곡 목록',
    exact: true,
  })
  const scroll = section.getByRole('group', {
    name: '전체 가로 스크롤',
    exact: true,
  })
  await expect(section.getByRole('article')).toHaveCount(size)
  const { step, end } = await scroll.evaluate((el) => ({
    step: el.clientWidth + Number((el as HTMLElement).dataset.gap ?? 0),
    end: el.scrollWidth - el.clientWidth,
  }))
  const next = section.getByRole('button', {
    name: '전체 다음 곡 보기',
    exact: true,
  })
  const previous = section.getByRole('button', {
    name: '전체 이전 곡 보기',
    exact: true,
  })
  const at = async (target: number) => {
    await expect
      .poll(() =>
        scroll.evaluate((el, goal) => Math.abs(el.scrollLeft - goal), target),
      )
      .toBeLessThan(1)
  }
  for (let i = 1; i <= 3; i++) {
    await next.click()
    await at(Math.min(end, i * step))
  }
  await expect(next).toHaveCount(0)
  await previous.click()
  await at(end - step)
  await next.click()
  await at(end)
  await previous.click()
  await at(end - step)
  await previous.click()
  await at(end - step * 2)
  await previous.click()
  await at(0)
  await expect(previous).toHaveCount(0)
  await next.click()
  await at(step)
  await expect(section.locator('article')).toHaveCount(songs.length)
})

test('한 곡만 직접 스크롤해도 양쪽 화살표로 실제 끝까지 이동할 수 있다', async ({
  page,
  isMobile,
}) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const size = isMobile ? 2 : 6
  const songs = Array.from({ length: size * 2 }, (_, i) => makeSong(i + 1))
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({ json: memberDetail }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) =>
    route.fulfill({
      json: { ...emptyPage, items: songs, totalCount: songs.length },
    }),
  )
  await page.goto(`/members/${member.id}`)
  const section = page.getByRole('region', {
    name: '전체 곡 목록',
    exact: true,
  })
  const scroll = section.getByRole('group', {
    name: '전체 가로 스크롤',
    exact: true,
  })
  await expect(section.getByRole('article')).toHaveCount(size)
  const oneCard = await scroll.evaluate(
    (el, count) =>
      (el.clientWidth + Number((el as HTMLElement).dataset.gap ?? 0)) / count,
    size,
  )
  await scroll.hover()
  await page.mouse.wheel(oneCard, 0)
  await expect
    .poll(() =>
      scroll.evaluate(
        (el, target) => Math.abs(el.scrollLeft - target),
        oneCard,
      ),
    )
    .toBeLessThan(1)
  const next = section.getByRole('button', {
    name: '전체 다음 곡 보기',
    exact: true,
  })
  const previous = section.getByRole('button', {
    name: '전체 이전 곡 보기',
    exact: true,
  })
  await expect(next).toBeVisible()
  await expect(previous).toBeVisible()
  await next.click()
  await expect
    .poll(() =>
      scroll.evaluate((el) => el.scrollWidth - el.clientWidth - el.scrollLeft),
    )
    .toBeLessThan(1)
  await expect(next).toHaveCount(0)
  await previous.click()
  await expect
    .poll(() => scroll.evaluate((el) => el.scrollLeft))
    .toBeLessThan(1)
  await expect(previous).toHaveCount(0)
  await expect(next).toBeVisible()
})
