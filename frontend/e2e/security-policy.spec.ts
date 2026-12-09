import { expect, test } from '@playwright/test'

test('production security headers preserve the app and block injected inline scripts', async ({
  page,
}) => {
  await page.route('**/api/**', (route) =>
    route.fulfill({
      status: 401,
      contentType: 'application/problem+json',
      body: '{"status":401,"code":"AUTHENTICATION_REQUIRED"}',
    }),
  )
  const response = await page.goto('/login')
  const headers = response!.headers()
  expect(headers['content-security-policy']).toContain("frame-ancestors 'none'")
  expect(headers['content-security-policy']).toContain(
    'https://www.youtube-nocookie.com',
  )
  expect(headers['x-content-type-options']).toBe('nosniff')
  expect(headers['x-frame-options']).toBe('DENY')
  expect(headers['referrer-policy']).toBe('strict-origin-when-cross-origin')
  await expect(page.locator('#root')).not.toBeEmpty()
  const injected = await page.evaluate(() => {
    const script = document.createElement('script')
    script.textContent =
      "document.documentElement.dataset.inlineExecuted = 'yes'"
    document.body.append(script)
    return document.documentElement.dataset.inlineExecuted
  })
  expect(injected).toBeUndefined()
})
