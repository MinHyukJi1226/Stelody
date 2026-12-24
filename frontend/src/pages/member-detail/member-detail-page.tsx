import { usePageTitle } from '@/shared/lib/use-page-title'
import { useQuery } from '@tanstack/react-query'
import { Navigate, useLocation, useParams } from 'react-router'
import { z } from 'zod'
import { memberDetailOptions } from '@/features/members/queries'
import { ApiError } from '@/shared/api/errors'
import { StatePanel } from '@/shared/ui/state-panel'
import { MemberProfile } from './components/member-profile'
import { MemberSkeleton } from './components/member-skeleton'
import { MemberState } from './components/member-state'
import { MemberSongs } from './components/member-songs'

export function MemberDetailPage() {
  const { memberId = '' } = useParams()
  const location = useLocation()
  const valid =
    z.uuid().safeParse(memberId).success ||
    /^[a-z][a-z0-9-]{0,39}$/.test(memberId)
  const query = useQuery({ ...memberDetailOptions(memberId), enabled: valid })
  usePageTitle(valid ? query.data?.member.name : undefined)
  const unavailable =
    !valid ||
    (query.error instanceof ApiError && [403, 404].includes(query.error.status))
  if (query.data?.member.slug && memberId !== query.data.member.slug) {
    return (
      <Navigate
        replace
        to={`/members/${query.data.member.slug}${location.search}${location.hash}`}
      />
    )
  }
  return (
    <div className="flex min-w-0 flex-1 flex-col">
      <div className="flex min-w-0 flex-1 flex-col gap-7 px-4 pb-8 pt-4 md:px-8 md:py-8">
        {unavailable ? (
          <>
            <h1 className="sr-only">멤버를 찾을 수 없습니다</h1>
            <div className="flex flex-1 items-center">
              <MemberState
                kind="unavailable"
                title="이 화면에 접근할 수 없습니다"
                description="존재하지 않거나 공개되지 않은 멤버입니다."
              />
            </div>
          </>
        ) : query.isPending ? (
          <MemberSkeleton />
        ) : !query.data ? (
          <>
            <h1 className="sr-only">멤버 상세 오류</h1>
            <div className="flex flex-1 items-center">
              <MemberState
                kind="error"
                title="불러오지 못했어요"
                description="연결 상태를 확인한 뒤 다시 시도해 주세요."
                onRetry={() => void query.refetch()}
              />
            </div>
          </>
        ) : (
          <>
            {query.isError && (
              <StatePanel
                title="멤버 정보를 갱신하지 못했습니다"
                description="이전에 불러온 정보를 표시하고 있습니다."
                onRetry={() => void query.refetch()}
              />
            )}
            <div className="grid min-w-0 items-start gap-7 lg:grid-cols-[272px_minmax(0,1fr)] lg:gap-8">
              <MemberProfile detail={query.data} />
              <MemberSongs
                key={query.data.member.id}
                memberId={query.data.member.id}
              />
            </div>
          </>
        )}
      </div>
    </div>
  )
}
