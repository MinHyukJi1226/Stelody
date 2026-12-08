import { fileURLToPath, URL } from 'node:url'
import { readFileSync } from 'node:fs'
import { sentryVitePlugin } from '@sentry/vite-plugin'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import { loadEnv } from 'vite'
import { defineConfig } from 'vitest/config'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  return {
    plugins: [
      react(),
      tailwindcss(),
      ...(env.SENTRY_AUTH_TOKEN && env.SENTRY_ORG && env.SENTRY_PROJECT
        ? [
            sentryVitePlugin({
              authToken: env.SENTRY_AUTH_TOKEN,
              org: env.SENTRY_ORG,
              project: env.SENTRY_PROJECT,
              telemetry: false,
              sourcemaps: { filesToDeleteAfterUpload: ['./dist/**/*.map'] },
            }),
          ]
        : []),
    ],
    build: {
      sourcemap:
        env.SENTRY_AUTH_TOKEN && env.SENTRY_ORG && env.SENTRY_PROJECT
          ? 'hidden'
          : false,
    },
    resolve: {
      alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
    },
    server: {
      port: 5173,
      strictPort: true,
      proxy: {
        '/api': {
          target: env.API_PROXY_TARGET ?? 'http://localhost:8080',
          changeOrigin: true,
        },
      },
    },
    preview: {
      headers: Object.fromEntries(
        (
          JSON.parse(
            readFileSync(new URL('./vercel.json', import.meta.url), 'utf8'),
          ) as {
            headers: {
              source: string
              headers: { key: string; value: string }[]
            }[]
          }
        ).headers
          .filter((rule) => rule.source === '/((?!api/).*)')
          .flatMap((rule) =>
            rule.headers.map(({ key, value }) => [key, value]),
          ),
      ),
    },
    test: {
      environment: 'jsdom',
      setupFiles: ['./src/test/setup.ts'],
      include: ['src/**/*.test.{ts,tsx}', 'security/**/*.test.ts'],
      clearMocks: true,
    },
  }
})
