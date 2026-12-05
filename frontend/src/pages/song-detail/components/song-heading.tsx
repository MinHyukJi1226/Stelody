import type { ReactNode } from 'react'
import type { SongDetail } from '@/features/songs/detail-queries'
import type { MemberCard } from '@/shared/api/types'
import { participantLabel } from '@/features/songs/participant-label'

export function SongHeading({
  detail,
  actions,
  members,
}: {
  detail: SongDetail
  actions: ReactNode
  members: readonly MemberCard[] | undefined
}) {
  const { song } = detail

  return (
    <header className="home-section-enter flex min-h-28 min-w-0 flex-wrap items-center justify-between gap-3 bg-surface px-4 py-4 md:min-h-[152px] md:px-8 md:py-5">
      <div className="flex min-w-0 flex-1 flex-col items-start gap-2">
        <span className="text-xs text-brand md:text-sm">
          {song.type === 'COVER' ? '커버' : '오리지널'}
        </span>
        <h1 className="text-2xl font-bold wrap-anywhere md:text-4xl">
          {song.title}
        </h1>
        <p className="text-sm text-muted wrap-anywhere md:text-base">
          {participantLabel(song, members)}
        </p>
      </div>
      {actions}
    </header>
  )
}
