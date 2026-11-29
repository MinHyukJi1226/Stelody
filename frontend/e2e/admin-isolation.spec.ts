import { test, expect } from './fixtures'

test('공개 앱은 관리자 계정에도 관리자 메뉴와 경로를 제공하지 않는다', async ({
  page,
}) => {
  await page.route('**/api/v1/me', (route) =>
    route.fulfill({
      json: {
        id: '00000000-0000-4000-8000-000000000001',
        email: 'admin@example.com',
        role: 'ADMIN',
        status: 'ACTIVE',
      },
    }),
  )
  let requests = 0
  await page.route('**/api/v1/admin/**', (route) => {
    requests++
    return route.fulfill({ status: 403, json: { code: 'ACCESS_DENIED' } })
  })
  await page.goto('/')
  await page.getByRole('button', { name: '메뉴 열기' }).click()
  await expect(page.getByRole('link', { name: /관리자/ })).toHaveCount(0)
  for (const path of ['/admin', '/admin/songs', '/admin/reviews']) {
    await page.goto(path)
    await expect(
      page.getByRole('heading', {
        name: '페이지를 찾을 수 없습니다',
        exact: true,
      }),
    ).toBeVisible()
  }
  expect(requests).toBe(0)
})
