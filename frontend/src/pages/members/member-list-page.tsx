import { useInfiniteQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { homeMembersOptions } from '@/features/members/queries'
import type { MemberCard } from '@/shared/api/types'
import { Artwork } from '@/shared/ui/artwork'
import { Button } from '@/shared/ui/button'
import { StatePanel } from '@/shared/ui/state-panel'

const portraitGrid =
  'grid grid-cols-2 gap-2.5 lg:grid-cols-[repeat(4,minmax(0,160px))] lg:gap-3'
const portraitCard =
  'flex min-h-[68px] min-w-0 items-center gap-2.5 rounded-[10px] bg-[#f6f8fb] px-2.5 py-[9px] [[data-theme=dark]_&]:bg-bg lg:min-h-40 lg:flex-col lg:justify-center lg:rounded-xl lg:px-1.5 lg:py-3'
const portraitImage =
  'size-12 rounded-full lg:aspect-square lg:h-auto lg:w-full lg:max-w-[106px] lg:rounded-[20px]'

function MemberPortrait({ member }: { member: MemberCard }) {
  return (
    <Link
      to={`/members/${member.slug ?? member.id}`}
      className={`${portraitCard} text-sm leading-[1.2] motion-safe:transition-transform motion-safe:duration-200 motion-safe:ease-out motion-safe:[@media(hover:hover)]:hover:scale-[1.03] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-brand lg:text-center lg:text-base`}
    >
      <Artwork src={member.profileImageUrl} avatar className={portraitImage} />
      <span className="min-w-0 [overflow-wrap:anywhere]">
        {member.name}
        {member.activityStatus === 'GRADUATED' && (
          <span className="sr-only"> (졸업)</span>
        )}
      </span>
    </Link>
  )
}

export function MemberListPage() {
  const query = useInfiniteQuery(homeMembersOptions)
  const members = [
    ...new Map(
      query.data?.pages
        .flatMap(({ items }) => items)
        .map((member) => [member.id, member]),
    ).values(),
  ]
  const units = new Map<string | null, MemberCard[]>()
  for (const member of members) {
    if (member.activityStatus === 'GRADUATED') continue
    const unit = units.get(member.unitName) ?? []
    unit.push(member)
    units.set(member.unitName, unit)
  }
  const graduates = members.filter(
    (member) => member.activityStatus === 'GRADUATED',
  )
  const groups = [
    ...[...units].map(([name, items]) => ({
      key: `unit:${name}`,
      name,
      items,
    })),
    ...(graduates.length
      ? [{ key: 'graduates', name: 'GRADUATE', items: graduates }]
      : []),
  ]
  const retry = () =>
    void (query.isFetchNextPageError ? query.fetchNextPage() : query.refetch())
  return (
    <div className="flex min-w-0 flex-1 flex-col">
      <section
        aria-labelledby="member-list-title"
        className="flex min-w-0 flex-1 flex-col gap-5 px-4 pb-8 pt-6 lg:gap-7 lg:px-8"
      >
        <h1
          id="member-list-title"
          className="home-section-enter text-[28px] font-bold leading-[1.2] lg:text-[32px]"
        >
          전체 멤버
        </h1>
        {query.isPending ? (
          <div
            role="status"
            aria-label="멤버 불러오는 중"
            aria-busy="true"
            className="grid gap-x-5 gap-y-[22px] lg:grid-cols-2 lg:gap-y-[30px]"
          >
            {[2, 4, 4, 4, 1].map((count, unitIndex) => (
              <div key={unitIndex} aria-hidden="true" className="grid gap-3">
                <div className="h-[22px] w-20 rounded bg-line lg:h-[26px]" />
                <div className={portraitGrid}>
                  {Array.from({ length: count }, (_, index) => (
                    <div key={index} className={portraitCard}>
                      <div className={`${portraitImage} shrink-0 bg-line`} />
                      <div className="h-4 w-20 max-w-full rounded bg-line" />
                    </div>
                  ))}
                </div>
              </div>
            ))}
          </div>
        ) : query.isError && !query.data ? (
          <StatePanel title="멤버를 불러오지 못했습니다" onRetry={retry} />
        ) : members.length === 0 ? (
          <StatePanel title="등록된 멤버가 없습니다" />
        ) : (
          <div
            className="home-section-enter grid min-w-0 grid-cols-1 gap-x-5 gap-y-[22px] lg:grid-cols-2 lg:gap-y-[30px]"
            aria-label="모든 멤버"
          >
            {groups.map((group) => (
              <section
                key={group.key}
                aria-label={group.name ?? undefined}
                className="flex min-w-0 flex-col gap-3"
              >
                {group.name && (
                  <h2 className="text-lg font-bold leading-[1.2] lg:text-[22px]">
                    {group.name}
                  </h2>
                )}
                <div className={portraitGrid}>
                  {group.items.map((member) => (
                    <MemberPortrait key={member.id} member={member} />
                  ))}
                </div>
              </section>
            ))}
          </div>
        )}
        {query.data && query.isError && (
          <StatePanel
            title="멤버를 더 불러오지 못했습니다"
            description="이미 불러온 멤버 목록은 유지됩니다."
            onRetry={retry}
          />
        )}
        {query.hasNextPage && !query.isError && (
          <Button
            disabled={query.isFetching}
            className="self-start"
            onClick={() => void query.fetchNextPage()}
          >
            {query.isFetching ? '멤버 불러오는 중…' : '멤버 더 보기'}
          </Button>
        )}
      </section>
    </div>
  )
}
