import { Link } from 'react-router'
import type { SongDetail } from '@/features/songs/detail-queries'
import { songPath } from '@/features/songs/song-path'
import { participantLabel } from '@/features/songs/participant-label'
import { useMemberDirectory } from '@/features/members/use-member-directory'
import { Artwork } from '@/shared/ui/artwork'
import chevron from '@/shared/assets/song-detail/chevron-right.svg'

export function RelatedCovers({
  songs,
}: {
  songs: SongDetail['relatedSongs']
}) {
  const members = useMemberDirectory(
    songs.some((song) => song.participants.length >= 2),
  )
  return (
    <div className="grid gap-3">
      {songs.map((song) => (
        <article
          key={song.id}
          className="rounded-xl border border-line bg-surface px-3 transition-transform duration-200 hover:scale-[1.01] focus-within:scale-[1.01] motion-reduce:transform-none motion-reduce:transition-none md:px-5"
        >
          <Link
            to={songPath(song)}
            aria-label={`${song.title} 상세 보기`}
            className="flex min-w-0 items-center gap-3 rounded-lg py-3 md:gap-5 md:py-4"
          >
            <Artwork
              src={song.thumbnailUrl}
              className="aspect-video w-[104px] shrink-0 rounded-lg md:w-40"
            />
            <div className="grid min-w-0 flex-1 gap-1">
              <h3 className="text-sm font-bold wrap-anywhere md:text-lg">
                {song.title}
              </h3>
              <p className="text-xs text-muted wrap-anywhere md:text-sm">
                {participantLabel(song, members)}
              </p>
            </div>
            <img src={chevron} alt="" className="shrink-0" />
          </Link>
        </article>
      ))}
    </div>
  )
}
