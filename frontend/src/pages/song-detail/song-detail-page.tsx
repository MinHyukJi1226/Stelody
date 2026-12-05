import { useEffect, useRef } from 'react'
import { SongMilestones } from './components/song-milestones'
import './song-detail.css'
import { participantLabel } from '@/features/songs/participant-label'
import { usePageTitle } from '@/shared/lib/use-page-title'
import { useQuery } from '@tanstack/react-query'
import { Navigate, useLocation, useParams } from 'react-router'
import { z } from 'zod'
import {
  songDetailOptions,
  type SongDetail,
} from '@/features/songs/detail-queries'
import { useMemberDirectory } from '@/features/members/use-member-directory'
import { RelatedCovers } from './components/related-covers'
import { ApiError } from '@/shared/api/errors'
import { StatePanel } from '@/shared/ui/state-panel'
import { PageState } from '@/shared/ui/page-state'
import { SongHeading } from './components/song-heading'
import { SongParticipants } from './components/song-participants'
import { SongVideo } from './components/song-video'
import { KaraokeNumbers, WorkInformation } from './components/song-resources'
import { SearchHelp } from './components/search-help'
import { PlaylistButton } from '@/features/playlists/playlist-button'
import { FavoriteButton } from '@/features/favorites/favorite-button'
import { isYoutubeId, songPath } from '@/features/songs/song-path'

export function SongDetailPage() {
  const { songId = '' } = useParams()
  const location = useLocation()
  const valid = z.uuid().safeParse(songId).success || isYoutubeId(songId)
  const query = useQuery({ ...songDetailOptions(songId), enabled: valid })
  const unavailable =
    !valid ||
    (query.error instanceof ApiError && [403, 404].includes(query.error.status))
  if (
    !unavailable &&
    query.data?.song.youtubeId &&
    isYoutubeId(query.data.song.youtubeId) &&
    songId !== query.data.song.youtubeId
  ) {
    return (
      <Navigate
        replace
        to={`${songPath(query.data.song)}${location.search}${location.hash}`}
      />
    )
  }
  return (
    <div className="flex min-w-0 flex-1 flex-col">
      {unavailable || !query.data ? (
        <div
          className={
            query.isPending && !unavailable
              ? 'flex flex-col gap-6 px-5 py-8 md:px-8'
              : 'flex min-w-0 flex-1 items-center px-5 py-8 md:px-8'
          }
        >
          {unavailable ? (
            <PageState
              heading="h1"
              kind="unavailable"
              title="노래를 찾을 수 없습니다"
              description="존재하지 않거나 공개되지 않은 노래입니다"
              action={{ to: '/songs', label: '전체곡 보기' }}
              showHome={false}
            />
          ) : query.isPending ? (
            <div
              role="status"
              aria-label="노래 상세 불러오는 중"
              className="flex flex-col gap-8"
              aria-busy="true"
            >
              <div className="h-10 w-24 rounded-xl bg-line" />
              <div className="h-12 w-2/3 rounded-xl bg-line" />
              <div className="h-14 w-1/3 rounded-xl bg-line" />
              <div className="aspect-video rounded-2xl bg-line" />
            </div>
          ) : (
            <PageState
              heading="h1"
              kind="error"
              title="노래 정보를 불러오지 못했습니다"
              description="잠시 후 다시 시도해 주세요."
              onRetry={() => void query.refetch()}
              action={{ to: '/songs', label: '전체곡 보기' }}
              showHome={false}
            />
          )}
        </div>
      ) : (
        <>
          {query.isError && (
            <div className="px-5 py-4 md:px-8">
              <StatePanel
                title="노래 정보를 갱신하지 못했습니다"
                description="이전에 불러온 정보를 표시하고 있습니다."
                onRetry={() => void query.refetch()}
              />
            </div>
          )}
          <SongContent
            key={`${query.data.song.id}-${query.data.representativeVideo.id}`}
            detail={query.data}
          />
        </>
      )}
    </div>
  )
}

function SongContent({ detail }: { detail: SongDetail }) {
  const contentRef = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const content = contentRef.current
    if (
      !content ||
      !('IntersectionObserver' in window) ||
      window.matchMedia('(prefers-reduced-motion: reduce)').matches
    )
      return
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue
          entry.target.setAttribute('data-scroll-state', 'visible')
          observer.unobserve(entry.target)
        }
      },
      { threshold: 0, rootMargin: '0px 0px -24px 0px' },
    )
    for (const section of content.children) {
      if (section.getBoundingClientRect().top < window.innerHeight - 24)
        continue
      section.setAttribute('data-scroll-state', 'waiting')
      observer.observe(section)
    }
    return () => observer.disconnect()
  }, [])
  const { song } = detail
  const members = useMemberDirectory(
    song.participants.some((participant) => participant.kind === 'MEMBER'),
  )
  usePageTitle(`${song.title} · ${participantLabel(song, members)}`)
  return (
    <>
      <SongHeading
        detail={detail}
        members={members}
        actions={
          <div className="flex max-w-full shrink-0 items-start gap-2">
            <FavoriteButton songId={song.id} songTitle={song.title} iconOnly />
            <PlaylistButton songId={song.id} iconOnly />
          </div>
        }
      />
      <SongVideo detail={detail} />
      <div
        ref={contentRef}
        className="song-detail-sections flex min-w-0 flex-col gap-8 px-4 py-5 md:px-8 md:py-6"
      >
        <SongMilestones detail={detail} />
        <section aria-labelledby="detail-title" className="grid min-w-0 gap-3">
          <h2 id="detail-title" className="text-lg font-bold md:text-[22px]">
            곡 상세 정보
          </h2>
          <div className="grid min-w-0 gap-6 rounded-xl border border-line bg-surface p-4 md:grid-cols-[minmax(0,3fr)_minmax(0,7fr)] md:p-6">
            <div className="flex min-w-0 flex-col gap-4 border-b border-line pb-4 md:border-r md:border-b-0 md:pr-6 md:pb-0">
              <SongParticipants song={song} members={members} />
              <section
                aria-labelledby="published-title"
                className="grid gap-2 border-t border-line pt-4"
              >
                <h2
                  id="published-title"
                  className="text-sm font-medium text-muted"
                >
                  공개일
                </h2>
                <div className="flex flex-col-reverse items-start gap-1">
                  <time className="text-sm" dateTime={song.publishedAt}>
                    {new Intl.DateTimeFormat('ko-KR', {
                      timeZone: 'Asia/Seoul',
                      year: 'numeric',
                      month: 'long',
                      day: '2-digit',
                    }).format(new Date(song.publishedAt))}{' '}
                    공개
                  </time>
                  {song.isSpecialEvent && (
                    <span className="text-xs text-brand wrap-anywhere">
                      {song.specialEventLabel || '특별한 날'}
                    </span>
                  )}
                </div>
              </section>
            </div>
            <div className="flex min-w-0 flex-col gap-3">
              <WorkInformation detail={detail} />
              {song.type === 'ORIGINAL' && (
                <KaraokeNumbers entries={detail.karaoke} />
              )}
            </div>
          </div>
        </section>
        {detail.relatedSongs.length > 0 && (
          <section
            aria-labelledby="related-title"
            className="home-section-enter flex min-w-0 flex-col gap-3"
          >
            <h2 id="related-title" className="text-lg font-bold leading-[1.5]">
              다른 멤버의 커버도 들어보세요
            </h2>
            <RelatedCovers songs={detail.relatedSongs} />
          </section>
        )}
        {detail.searchHelp.visibility === 'DIFFICULT' && (
          <SearchHelp detail={detail} />
        )}
      </div>
    </>
  )
}
