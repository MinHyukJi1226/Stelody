import { useEffect } from 'react'
import { useRouteError, isRouteErrorResponse } from 'react-router'
import { captureException } from '@sentry/react'
import { PageState } from '@/shared/ui/page-state'
import { StatePageLayout } from '@/shared/ui/state-page-layout'

export function RouteErrorPage() {
  const error = useRouteError()
  useEffect(() => {
    if (!isRouteErrorResponse(error) || error.status >= 500) {
      captureException(error)
    }
  }, [error])
  return (
    <StatePageLayout>
      <PageState
        heading="h1"
        kind="error"
        title="화면을 불러오지 못했습니다"
        description="잠시 후 다시 시도해 주세요."
        onRetry={() => window.location.reload()}
        action={{ to: '/', label: '홈으로' }}
      />
    </StatePageLayout>
  )
}
