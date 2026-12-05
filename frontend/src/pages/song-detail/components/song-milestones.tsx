import { useId, useState } from 'react'
import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query'
import {
  songMilestonesOptions,
  type SongDetail,
} from '@/features/songs/detail-queries'
import { ApiError } from '@/shared/api/errors'
import { Button } from '@/shared/ui/button'
import down from '@/shared/assets/song-detail/chevron-down.svg'
import downDark from '@/shared/assets/song-detail/chevron-down-dark.svg'

const number = new Intl.NumberFormat('ko-KR')
const date = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})
const day = (value: string) => {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Seoul',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date(value))
  const get = (key: string) => Number(parts.find((p) => p.type === key)!.value)
  return Date.UTC(get('year'), get('month') - 1, get('day')) / 86400000
}
export function SongMilestones({ detail }: { detail: SongDetail }) {
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const id = useId()
  const { song, representativeVideo } = detail
  const query = useInfiniteQuery({
    ...songMilestonesOptions(song.id, representativeVideo.id),
    enabled: open,
  })
  const pages = query.data?.pages ?? []
  const mismatch = pages.some((page) => page.videoId !== representativeVideo.id)
  const changed =
    mismatch ||
    (query.error instanceof ApiError &&
      query.error.code === 'MILESTONE_VIDEO_CHANGED')
  const items = changed
    ? []
    : [
        ...new Map(
          pages
            .flatMap((page) => page.items)
            .map((item) => [item.target, item]),
        ).values(),
      ]
  const target =
    song.viewCount === null
      ? null
      : (Math.floor(song.viewCount / 100000) + 1) * 100000
  return (
    <section
      aria-label="조회수 달성 기록"
      className="song-milestones overflow-hidden rounded-xl border"
    >
      <div className="px-4 pt-4 pb-3 md:px-6 md:pt-5">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <p className="text-[13px] font-bold md:text-xl">
            현재 조회수{' '}
            {song.viewCount === null
              ? '미수집'
              : `${number.format(song.viewCount)}회`}
          </p>
          {target !== null && song.viewCount !== null && (
            <p className="flex flex-wrap items-baseline gap-2 text-xs md:text-base">
              <span>{number.format(target / 10000)}만 회까지</span>
              <strong className="milestone-accent text-[15px] md:text-2xl">
                {number.format(target - song.viewCount)}회 남았어요
              </strong>
            </p>
          )}
        </div>
        {target !== null && song.viewCount !== null && (
          <>
            <div
              role="progressbar"
              aria-label="다음 조회수 목표"
              aria-valuemin={target - 100000}
              aria-valuemax={target}
              aria-valuenow={song.viewCount}
              className="milestone-track mt-3 h-[9px] overflow-hidden rounded-full md:mt-5 md:h-2.5"
            >
              <div
                className="milestone-fill h-full rounded-full"
                style={{
                  width: `${Math.min(100, ((song.viewCount - (target - 100000)) / 100000) * 100)}%`,
                }}
              />
            </div>
            <div className="mt-2 flex justify-between gap-3 text-xs">
              <span>{number.format(target - 100000)}</span>
              <span>{number.format(target)}</span>
            </div>
          </>
        )}
      </div>
      <button
        type="button"
        aria-expanded={open}
        aria-controls={id}
        onClick={() => setOpen(!open)}
        className="milestone-divider flex cursor-pointer min-h-11 w-full items-center justify-between gap-3 border-t px-4 py-2.5 text-left md:px-6"
      >
        <span className="text-sm font-bold md:text-base">달성 기록</span>
        <span className="flex items-center gap-2 text-xs text-muted">
          {open ? '접기' : '펼치기'}
          <span
            className={`transition-transform duration-200 motion-reduce:transition-none ${open ? 'rotate-180' : ''}`}
          >
            <img src={down} alt="" className="milestone-chevron-light" />
            <img src={downDark} alt="" className="milestone-chevron-dark" />
          </span>
        </span>
      </button>
      <div
        id={id}
        aria-hidden={!open}
        inert={!open}
        className={`grid transition-[grid-template-rows,opacity,visibility] duration-200 ease-out motion-reduce:transition-none ${open ? 'visible grid-rows-[1fr] opacity-100' : 'invisible grid-rows-[0fr] opacity-0'}`}
      >
        <div className="min-h-0 overflow-hidden">
          <div className="px-4 pb-2 md:px-6">
            {changed ? (
              <div role="status" className="py-3 text-sm">
                대표 영상이 변경되었습니다.{' '}
                <Button
                  variant="secondary"
                  onClick={() => {
                    void client.invalidateQueries({
                      predicate: (q) =>
                        q.queryKey[0] === 'songs' &&
                        q.queryKey[1] === 'detail' &&
                        q.queryKey.length === 3,
                    })
                    void client.resetQueries({
                      queryKey: songMilestonesOptions(
                        song.id,
                        representativeVideo.id,
                      ).queryKey,
                      exact: true,
                    })
                  }}
                >
                  다시 확인
                </Button>
              </div>
            ) : query.isPending ? (
              <p role="status" className="py-3 text-sm">
                달성 기록 불러오는 중
              </p>
            ) : (
              <>
                {query.isError && (
                  <div role="status" className="py-3 text-sm">
                    달성 기록을 불러오지 못했습니다.{' '}
                    <Button
                      variant="secondary"
                      onClick={() =>
                        void (query.isFetchNextPageError
                          ? query.fetchNextPage()
                          : query.refetch())
                      }
                    >
                      다시 시도
                    </Button>
                  </div>
                )}
                {!query.isError && !items.length && (
                  <p className="py-3 text-sm text-muted">
                    아직 확인된 달성 기록이 없습니다.
                  </p>
                )}
                <ol className="divide-y divide-line">
                  {items.map((item, index) => {
                    const previous = items[index + 1]
                    const elapsed = previous
                      ? day(item.detectedAt) - day(previous.detectedAt)
                      : null
                    return (
                      <li
                        key={item.target}
                        className="flex items-center gap-2.5 py-2.5 md:py-3"
                      >
                        <span
                          aria-hidden="true"
                          className="milestone-check grid size-7 shrink-0 place-items-center rounded-full font-bold"
                        >
                          ✓
                        </span>
                        <strong className="min-w-0 flex-1 text-sm wrap-anywhere md:text-[17px]">
                          {number.format(item.target / 10000)}만 회 달성
                        </strong>
                        <div className="shrink-0 text-right text-xs text-muted md:text-sm">
                          <time dateTime={item.detectedAt}>
                            확인일 {date.format(new Date(item.detectedAt))}
                          </time>
                          {elapsed !== null && elapsed >= 0 && (
                            <p className="milestone-accent mt-1 text-[11px] font-medium md:text-[13px]">
                              + {elapsed}일
                            </p>
                          )}
                        </div>
                      </li>
                    )
                  })}
                </ol>
                {query.hasNextPage && (
                  <Button
                    variant="secondary"
                    disabled={query.isFetchingNextPage}
                    onClick={() => void query.fetchNextPage()}
                  >
                    {query.isFetchingNextPage ? '불러오는 중…' : '더 보기'}
                  </Button>
                )}
              </>
            )}
          </div>
        </div>
      </div>
    </section>
  )
}
