import { test, expect, emptyPage } from './fixtures'
import {
  member,
  graduate,
  memberDetail,
  memberSong,
  memberSongs,
} from './member-fixtures'

test.beforeEach(async ({ page }) => {
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({ json: memberDetail }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) =>
    route.fulfill({ json: memberSongs }),
  )
})

test('멤버 목록은 유닛별 프로필과 졸업 섹션을 표시하고 공통 검색 헤더를 사용한다', async ({
  page,
}) => {
  await page.emulateMedia({ reducedMotion: 'reduce' })
  const rows = [
    ...['Everys', 'Universe', 'Cliché', 'ABYSS'].flatMap((unitName, index) =>
      Array.from({ length: index === 0 ? 2 : 4 }, (_, j) => ({
        ...member,
        id: `00000000-0000-4000-8000-${String(200 + index * 10 + j).padStart(12, '0')}`,
        name: `${unitName} 멤버 ${j + 1}`,
        unitName,
      })),
    ),
    graduate,
  ]
  await page.route('**/api/v1/members?*', (route) =>
    route.fulfill({ json: { items: rows, hasNext: false, nextCursor: null } }),
  )
  await page.goto('/members')
  await expect(page.getByRole('heading', { level: 2 })).toHaveText([
    'Everys',
    'Universe',
    'Cliché',
    'ABYSS',
    'GRADUATE',
  ])
  for (const [unit, count] of [
    ['Everys', 2],
    ['Universe', 4],
    ['Cliché', 4],
    ['ABYSS', 4],
    ['GRADUATE', 1],
  ] as const) {
    const section = page.getByRole('region', { name: unit, exact: true })
    await expect(section.getByRole('link')).toHaveCount(count)
  }
  await expect(
    page
      .getByRole('region', { name: 'GRADUATE', exact: true })
      .getByRole('link'),
  ).toHaveAttribute('href', `/members/${graduate.id}`)
  const viewport = page.viewportSize()!
  const everys = page.getByRole('region', { name: 'Everys', exact: true })
  const universe = page.getByRole('region', { name: 'Universe', exact: true })
  const card = everys.getByRole('link').first()
  const portrait = card.locator('span[aria-hidden="true"]').first()
  for (const width of [1440, 1024, 390]) {
    await page.setViewportSize({ ...viewport, width })
    const first = (await everys.boundingBox())!
    const second = (await universe.boundingBox())!
    if (width >= 1024) {
      expect(second.x).toBeGreaterThan(first.x)
      expect(second.y).toBeCloseTo(first.y)
      await expect(card).toHaveCSS('flex-direction', 'column')
      await expect(card).toHaveCSS('font-size', '16px')
    } else {
      expect(second.x).toBeCloseTo(first.x)
      expect(second.y).toBeGreaterThan(first.y)
      await expect(card).toHaveCSS('width', '174px')
      await expect(card).toHaveCSS('height', '68px')
      await expect(portrait).toHaveCSS('width', '48px')
    }
    if (width === 1440) {
      await expect(card).toHaveCSS('width', '160px')
      await expect(card).toHaveCSS('height', '160px')
      await expect(portrait).toHaveCSS('width', '106px')
    }
  }
  await page.setViewportSize(viewport)
  await expect(page.getByRole('contentinfo')).toContainText(
    'Stelody는 공식 서비스가 아닌 팬이 제작한 비영리·비공식 서비스입니다.',
  )
  await page.getByRole('searchbox').fill('유니')
  await page.getByRole('searchbox').press('Enter')
  await expect(page).toHaveURL(/\/search\?q=/)
  await page.goBack()
  await expect(page.getByRole('searchbox')).toHaveValue('')
  await page.getByRole('button', { name: '메뉴 열기' }).click()
  await page
    .getByRole('button', { name: '다크 모드로 변경', exact: true })
    .click()
  await page.keyboard.press('Escape')
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= innerWidth,
    ),
  ).toBe(true)
})

test('멤버 목록은 서버 순서·졸업 표시를 유지하고 추가 페이지 중복을 제거한다', async ({
  page,
}) => {
  const cursors: (string | null)[] = []
  await page.route('**/api/v1/members?*', (route) => {
    const p = new URL(route.request().url()).searchParams
    expect(p.get('status')).toBe('ALL')
    cursors.push(p.get('cursor'))
    return route.fulfill({
      json: p.has('cursor')
        ? { items: [member, graduate], hasNext: false, nextCursor: null }
        : { items: [member], hasNext: true, nextCursor: 'members+/=&next' },
    })
  })
  await page.goto('/members')
  await expect(page.getByRole('heading', { name: '전체 멤버' })).toBeVisible()
  await page.getByRole('button', { name: '멤버 더 보기' }).click()
  const roster = page.getByLabel('모든 멤버', { exact: true })
  await expect(roster.getByRole('link')).toHaveCount(2)
  await expect(roster.getByRole('link').nth(0)).toHaveAccessibleName(
    member.name,
  )
  await expect(roster.getByRole('link').nth(1)).toHaveAccessibleName(
    `${graduate.name} (졸업)`,
  )
  expect(cursors).toEqual([null, 'members+/=&next'])
  await roster.getByRole('link', { name: member.name, exact: true }).click()
  await expect(
    page.getByRole('heading', { name: member.name, exact: true }),
  ).toBeVisible()
  await expect(page.getByText('Universe', { exact: true })).toBeVisible()
  await expect(
    page.getByRole('link', { name: '공식 YouTube', exact: true }),
  ).toHaveAttribute('href', memberDetail.channels[0]!.url)
  await expect(
    page.getByRole('link', { name: '치지직 채널', exact: true }),
  ).toHaveAttribute('rel', 'noopener noreferrer')
  await page.goBack()
  await expect(roster.getByRole('link')).toHaveCount(2)
  expect(cursors).toHaveLength(2)
})

test('멤버 목록의 로딩·오류·재시도·빈 목록을 구분한다', async ({ page }) => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  let fail = true
  await page.route('**/api/v1/members?*', async (route) => {
    await gate
    await route.fulfill(
      fail
        ? { status: 400, json: { code: 'INVALID_CATALOG_QUERY' } }
        : { json: emptyPage },
    )
  })
  try {
    await page.goto('/members')
    await expect(
      page.getByRole('status', { name: '멤버 불러오는 중' }),
    ).toBeVisible()
    release()
    await expect(
      page.getByText('멤버를 불러오지 못했습니다', { exact: true }),
    ).toBeVisible()
    fail = false
    await page.getByRole('button', { name: '다시 시도', exact: true }).click()
    await expect(
      page.getByText('등록된 멤버가 없습니다', { exact: true }),
    ).toBeVisible()
  } finally {
    release()
  }
})

test('10곡씩 표시하고 3D 탭은 별도 필터·커서로 조회한다', async ({ page }) => {
  const requests: URLSearchParams[] = []
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) => {
    const params = new URL(route.request().url()).searchParams
    requests.push(params)
    if (params.get('videoVersion') === '3D') {
      return route.fulfill({
        json: {
          ...emptyPage,
          totalCount: 1,
          items: [
            {
              ...memberSong(20),
              videoVersion: 'STANDARD',
            },
          ],
        },
      })
    }
    if (params.has('cursor'))
      return route.fulfill({
        json: { ...emptyPage, totalCount: 11, items: [memberSong(11)] },
      })
    return route.fulfill({
      json: {
        ...emptyPage,
        items: Array.from({ length: 10 }, (_, i) => memberSong(i + 1)),
        totalCount: 11,
        hasNext: true,
        nextCursor: 'next+/=',
      },
    })
  })
  await page.goto(`/members/${member.id}`)
  const list = page.getByRole('region', { name: '멤버 곡 목록', exact: true })
  await expect(list.getByRole('link')).toHaveCount(10)
  await expect(list.getByRole('heading', { name: '전체 곡' })).toBeVisible()
  await expect(list.getByText('총 11곡', { exact: true })).toBeVisible()
  await expect(list.getByRole('status')).toHaveText('1–10 / 전체 11곡')
  await list.getByRole('button', { name: '다음 페이지' }).click()
  await expect(list.getByRole('status')).toHaveText('11–11 / 전체 11곡')
  expect(requests.find((p) => p.has('cursor'))?.get('cursor')).toBe('next+/=')
  await list.getByRole('button', { name: '이전 페이지' }).click()
  await expect(list.getByRole('link')).toHaveCount(10)
  await list.getByRole('button', { name: '3D 라이브', exact: true }).click()
  await expect(list.getByRole('link', { name: /3D LIVE/ })).toHaveAttribute(
    'href',
    `/songs/${memberSong(20).id}`,
  )
  await expect(list.getByText('3D LIVE', { exact: true })).toBeVisible()
  await expect(
    list.getByRole('heading', { name: '3D 라이브 곡' }),
  ).toBeVisible()
  await expect(list.getByText('총 1곡', { exact: true })).toBeVisible()
  expect(
    requests
      .filter((p) => p.get('videoVersion') === '3D')
      .map((p) => p.get('size')),
  ).toEqual(['1', '10'])
  expect(requests.at(-1)?.has('cursor')).toBe(false)
})

test('잘못된 멤버 주소는 요청하지 않고 없는 멤버·비공개·오류를 구분한다', async ({
  page,
}) => {
  let calls = 0
  let status = 404
  await page.route(`**/api/v1/members/${member.id}`, (route) => {
    calls++
    return route.fulfill(
      status === 200
        ? { json: memberDetail }
        : {
            status,
            json: { code: status === 404 ? 'NOT_FOUND' : 'INTERNAL_ERROR' },
          },
    )
  })
  await page.goto('/members/invalid')
  await expect(
    page.getByRole('heading', { name: '멤버를 찾을 수 없습니다', exact: true }),
  ).toBeAttached()
  expect(calls).toBe(0)
  await page.goto(`/members/${member.id}`)
  await expect(
    page.getByRole('heading', {
      name: '이 화면에 접근할 수 없습니다',
      exact: true,
    }),
  ).toBeVisible()
  status = 403
  await page.reload()
  await expect(
    page.getByRole('heading', {
      name: '이 화면에 접근할 수 없습니다',
      exact: true,
    }),
  ).toBeVisible()
  status = 500
  await page.reload()
  await expect(
    page.getByRole('heading', { name: '불러오지 못했어요', exact: true }),
  ).toBeVisible()
  status = 200
  await page.getByRole('button', { name: '다시 시도', exact: true }).click()
  await expect(
    page.getByRole('heading', { name: member.name, exact: true }),
  ).toBeVisible()
})

test('공개 곡이 없어도 프로필과 섹션별 0곡을 표시하고 미등록 링크를 추정하지 않는다', async ({
  page,
}) => {
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({
      json: {
        member: {
          ...member,
          unitName: null,
          generation: null,
          chzzkUrl: null,
          xUrl: null,
        },
        channels: [],
      },
    }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) =>
    route.fulfill({ json: emptyPage }),
  )
  await page.goto(`/members/${member.id}`)
  await expect(
    page.getByRole('heading', { name: member.name, exact: true }),
  ).toBeVisible()
  await expect(page.getByText('조건에 맞는 공개 곡이 없습니다')).toBeVisible()
  await expect(page.getByLabel('공식 채널 링크')).toHaveCount(0)
})

test('졸업 멤버·복수 채널·긴 이름·이미지 실패를 처리하고 위험한 링크는 숨긴다', async ({
  page,
}) => {
  await page.route('**/broken-profile.png', (route) =>
    route.fulfill({ status: 404 }),
  )
  const name = '긴 멤버 이름'.repeat(8)
  await page.route(`**/api/v1/members/${graduate.id}`, (route) =>
    route.fulfill({
      json: {
        member: {
          ...graduate,
          name,
          profileImageUrl: '/broken-profile.png',
          chzzkUrl: 'javascript:alert(1)',
          xUrl: 'not-a-url',
        },
        channels: [
          {
            name: '공식 채널',
            youtubeId: 'one',
            url: 'https://www.youtube.com/channel/one',
          },
          {
            name: '음악 채널',
            youtubeId: 'two',
            url: 'https://www.youtube.com/channel/two',
          },
        ],
      },
    }),
  )
  await page.route(`**/api/v1/members/${graduate.id}/songs?*`, (route) =>
    route.fulfill({ json: memberSongs }),
  )
  await page.goto(`/members/${graduate.id}`)
  await expect(
    page.getByRole('heading', { name: `${name} (졸업)`, exact: true }),
  ).toBeVisible()
  await expect(page.getByText('GRADUATE', { exact: true })).toBeVisible()
  const links = page.getByLabel('공식 채널 링크')
  await expect(links.getByRole('link')).toHaveCount(2)
  await expect(
    links.getByRole('link', { name: 'YouTube · 음악 채널', exact: true }),
  ).toHaveAttribute('href', 'https://www.youtube.com/channel/two')
  await expect(page.locator('a[href^="javascript:"]')).toHaveCount(0)
  await expect(page.locator('img[src="/broken-profile.png"]')).toHaveCount(0)
  const viewport = page.viewportSize()!
  for (const width of [viewport.width, 320]) {
    await page.setViewportSize({ ...viewport, width })
    for (let i = 0; i < 2; i++) {
      expect(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= innerWidth,
        ),
      ).toBe(true)
      await page.getByRole('button', { name: '메뉴 열기' }).click()
      await page.getByRole('button', { name: /모드로 변경$/ }).click()
      await page.keyboard.press('Escape')
    }
  }
})

test('멤버 상세와 곡 목록은 각각 로딩하고 곡 오류에서도 프로필을 유지한다', async ({
  page,
}) => {
  let releaseDetail!: () => void
  let releaseSongs!: () => void
  const detailGate = new Promise<void>((resolve) => {
    releaseDetail = resolve
  })
  const songsGate = new Promise<void>((resolve) => {
    releaseSongs = resolve
  })
  let fail = true
  await page.route(`**/api/v1/members/${member.id}`, async (route) => {
    await detailGate
    await route.fulfill({ json: memberDetail })
  })
  await page.route(`**/api/v1/members/${member.id}/songs?*`, async (route) => {
    await songsGate
    await route.fulfill(
      fail
        ? { status: 400, json: { code: 'INVALID_CATALOG_QUERY' } }
        : { json: memberSongs },
    )
  })
  try {
    await page.goto(`/members/${member.id}`)
    await expect(
      page.getByRole('status', { name: '멤버 상세 불러오는 중' }),
    ).toBeVisible()
    releaseDetail()
    await expect(
      page.getByRole('heading', { name: member.name, exact: true }),
    ).toBeVisible()
    const section = page.getByRole('region', {
      name: '멤버 곡 목록',
      exact: true,
    })
    await expect(
      section.getByRole('status', { name: '노래 불러오는 중' }),
    ).toBeVisible()
    releaseSongs()
    await expect(
      section.getByText('노래를 불러오지 못했어요', { exact: true }),
    ).toBeVisible()
    await expect(
      page.getByRole('heading', { name: member.name, exact: true }),
    ).toBeVisible()
    fail = false
    await section
      .getByRole('button', { name: '다시 시도', exact: true })
      .click()
    await expect(section.getByRole('link')).toHaveCount(2)
  } finally {
    releaseDetail()
    releaseSongs()
  }
})

test('잘못된 URL 필터는 곡 요청을 막고 초기화 후 기본 목록을 조회한다', async ({
  page,
}) => {
  let calls = 0
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) => {
    if (new URL(route.request().url()).searchParams.get('size') === '10')
      calls++
    return route.fulfill({ json: memberSongs })
  })
  await page.goto(`/members/${member.id}?multipleParticipants=invalid`)
  await expect(
    page.getByText('곡 조회 조건이 올바르지 않습니다', { exact: true }),
  ).toBeVisible()
  expect(calls).toBe(0)
  await page.getByRole('button', { name: '다시 시도', exact: true }).click()
  await expect(page).toHaveURL(`/members/${member.id}`)
  await expect(
    page
      .getByRole('region', { name: '멤버 곡 목록', exact: true })
      .getByRole('link'),
  ).toHaveCount(2)
  expect(calls).toBe(1)
})

test('영문 멤버 주소는 상세를 조회하고 UUID로 곡을 조회한다', async ({
  page,
}) => {
  let uuidSongs = 0
  await page.route('**/api/v1/members/by-slug/tabi', (route) =>
    route.fulfill({
      json: { ...memberDetail, member: { ...member, slug: 'tabi' } },
    }),
  )
  await page.route(`**/api/v1/members/${member.id}/songs?*`, (route) => {
    uuidSongs++
    return route.fulfill({ json: memberSongs })
  })
  await page.goto('/members/tabi')
  await expect(
    page.getByRole('heading', { name: member.name, exact: true }),
  ).toBeVisible()
  await expect.poll(() => uuidSongs).toBeGreaterThan(0)
  await expect(page).toHaveURL(/\/members\/tabi$/)
})

test('기존 UUID 주소는 조건과 해시를 보존하며 영문 주소로 전환한다', async ({
  page,
}) => {
  const detail = { ...memberDetail, member: { ...member, slug: 'tabi' } }
  await page.route(`**/api/v1/members/${member.id}`, (route) =>
    route.fulfill({ json: detail }),
  )
  await page.route('**/api/v1/members/by-slug/tabi', (route) =>
    route.fulfill({ json: detail }),
  )
  await page.goto(`/members/${member.id}?type=COVER&sort=OLDEST#songs`)
  await expect(page).toHaveURL('/members/tabi?type=COVER&sort=OLDEST#songs')
  await expect(
    page.getByRole('heading', { name: member.name, exact: true }),
  ).toBeVisible()
})

test('멤버 목록 링크는 영문 주소를 사용한다', async ({ page }) => {
  await page.route('**/api/v1/members?*', (route) =>
    route.fulfill({
      json: {
        items: [{ ...member, slug: 'tabi' }],
        nextCursor: null,
        hasNext: false,
      },
    }),
  )
  await page.goto('/members')
  await expect(
    page.getByRole('link', { name: member.name, exact: true }),
  ).toHaveAttribute('href', '/members/tabi')
})

test('등록되지 않은 영문 주소는 접근 불가 상태를 표시한다', async ({
  page,
}) => {
  await page.route('**/api/v1/members/by-slug/unknown', (route) =>
    route.fulfill({
      status: 404,
      json: { code: 'NOT_FOUND', message: '없음', fieldErrors: [] },
    }),
  )
  await page.goto('/members/unknown')
  await expect(
    page.getByRole('heading', { name: '이 화면에 접근할 수 없습니다' }),
  ).toBeVisible()
})
