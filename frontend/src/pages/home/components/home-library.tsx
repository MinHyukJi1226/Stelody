import { useMediaQuery } from '@/shared/lib/use-media-query'
import { useEffect } from 'react'
import { useInfiniteQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { favoriteListOptions } from '@/features/favorites/queries'
import type { Playlist } from '@/features/playlists/api'
import { playlistListOptions } from '@/features/playlists/queries'
import { PlaylistCover } from '@/features/playlists/playlist-cover'
import { playlistPath } from '@/features/playlists/playlist-path'
import { StatePanel } from '@/shared/ui/state-panel'
import { HomeSection } from './home-section'
import { HomeSongGrid, HomeSongSkeleton, homeGrid } from './home-song-grid'
import { HomeCarousel } from './home-song-carousel'

function PlaylistPreview({
  playlist,
  userId,
}: {
  playlist: Playlist
  userId: string
}) {
  return (
    <Link
      to={playlistPath(playlist)}
      className="grid w-4/5 min-w-0 gap-2 rounded-lg"
    >
      <PlaylistCover playlist={playlist} userId={userId} />
      <span className="truncate text-sm" title={playlist.name}>
        {playlist.name}
      </span>
      <span className="text-xs text-muted">
        {playlist.totalCount.toLocaleString('ko-KR')}곡
      </span>
    </Link>
  )
}

export function HomeLibrary({ userId }: { userId: string }) {
  const desktop = useMediaQuery('(min-width:1024px)')
  const songPageSize = 6
  const playlists = useInfiniteQuery(playlistListOptions(userId))
  const favorites = useInfiniteQuery(favoriteListOptions(userId))
  const lists = playlists.data?.pages.flatMap((page) => page.items) ?? []
  const songs =
    favorites.data?.pages.flatMap((page) =>
      page.items.flatMap((item) =>
        item.available && item.song ? [item.song] : [],
      ),
    ) ?? []
  const needsMoreFavorites =
    favorites.hasNextPage &&
    songs.length < Math.min(7, favorites.data?.pages[0]?.availableCount ?? 0)
  const loadingFavorites =
    favorites.isPending || (needsMoreFavorites && !favorites.isError)
  const { fetchNextPage, isFetching, isError, dataUpdatedAt } = favorites

  useEffect(() => {
    if (needsMoreFavorites && !isFetching && !isError) {
      void fetchNextPage()
    }
  }, [needsMoreFavorites, isFetching, isError, fetchNextPage, dataUpdatedAt])

  return (
    <>
      {(playlists.isPending || playlists.isError || lists.length > 0) && (
        <HomeSection title="나의 플레이리스트" loading={playlists.isPending}>
          {playlists.isPending ? (
            <div
              role="status"
              aria-label="플레이리스트 불러오는 중"
              className={homeGrid}
            >
              <div className="aspect-square w-4/5 rounded-lg bg-line" />
            </div>
          ) : playlists.isError && !playlists.data ? (
            <StatePanel
              title="플레이리스트를 불러오지 못했습니다"
              onRetry={() => void playlists.refetch()}
            />
          ) : (
            <>
              <HomeCarousel
                label="나의 플레이리스트"
                square
                layout="home"
                scrollable
                hasMore={playlists.hasNextPage}
                lastPageFull={lists.length % 6 === 0}
                loadingMore={playlists.isFetchingNextPage}
                onBeforeNext={async (page) => {
                  let count = lists.length
                  let hasNext = playlists.hasNextPage
                  while (count < (page + 1) * 6 && hasNext) {
                    const result = await playlists.fetchNextPage()
                    if (result.isError) return count > page * 6
                    count =
                      result.data?.pages.flatMap(({ items }) => items).length ??
                      0
                    hasNext = result.hasNextPage
                  }
                  return count > page * 6
                }}
                pages={Array.from(
                  { length: Math.ceil(lists.length / 6) },
                  (_, index) => (
                    <div key={index} className={homeGrid}>
                      {lists
                        .slice(index * 6, (index + 1) * 6)
                        .map((playlist) => (
                          <PlaylistPreview
                            key={playlist.id}
                            playlist={playlist}
                            userId={userId}
                          />
                        ))}
                    </div>
                  ),
                )}
              />
              {playlists.isError && (
                <StatePanel
                  title="플레이리스트를 더 불러오지 못했습니다"
                  onRetry={() => void playlists.fetchNextPage()}
                />
              )}
            </>
          )}
        </HomeSection>
      )}
      {(loadingFavorites || favorites.isError || songs.length > 0) && (
        <HomeSection title="내가 좋아하는 곡" loading={loadingFavorites}>
          {loadingFavorites ? (
            <HomeSongSkeleton />
          ) : favorites.isError && !favorites.data ? (
            <StatePanel
              title="좋아하는 곡을 불러오지 못했습니다"
              onRetry={() => void favorites.refetch()}
            />
          ) : (
            <>
              <HomeCarousel
                key={String(desktop)}
                label="내가 좋아하는 곡"
                layout="home"
                scrollable
                hasMore={
                  favorites.hasNextPage &&
                  (favorites.data?.pages[0]?.availableCount ?? songs.length) >
                    songPageSize
                }
                itemsPerPage={desktop ? songPageSize : undefined}
                itemCount={songs.length}
                lastPageFull={songs.length % songPageSize === 0}
                loadingMore={favorites.isFetchingNextPage}
                onBeforeNext={async (page) => {
                  let count = songs.length
                  let hasNext = favorites.hasNextPage
                  while (count < (page + 1) * songPageSize && hasNext) {
                    const result = await favorites.fetchNextPage()
                    if (result.isError) return count > page * songPageSize
                    count =
                      result.data?.pages.flatMap(({ items }) =>
                        items.filter((item) => item.available && item.song),
                      ).length ?? 0
                    hasNext = result.hasNextPage
                  }
                  return count > page * songPageSize
                }}
                pages={Array.from(
                  { length: Math.ceil(songs.length / songPageSize) },
                  (_, index) => (
                    <HomeSongGrid
                      key={index}
                      songs={songs.slice(
                        index * songPageSize,
                        (index + 1) * songPageSize,
                      )}
                    />
                  ),
                )}
              />
              {favorites.isError && (
                <StatePanel
                  title="좋아하는 곡을 더 불러오지 못했습니다"
                  onRetry={() => void favorites.fetchNextPage()}
                />
              )}
            </>
          )}
        </HomeSection>
      )}
    </>
  )
}
