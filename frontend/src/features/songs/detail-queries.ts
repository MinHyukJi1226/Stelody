import { infiniteQueryOptions, queryOptions } from '@tanstack/react-query'
import { apiClient } from '@/shared/api/client'
import type { ApiSchemas } from '@/shared/api/types'
import { isYoutubeId } from './song-path'

export type SongDetail = ApiSchemas['com.stelody.song.dto.SongDtos.Detail']
export const songDetailOptions = (id: string) =>
  queryOptions({
    queryKey: ['songs', 'detail', id],
    queryFn: ({ signal }) =>
      apiClient.request<SongDetail>(
        `/songs/${isYoutubeId(id) ? 'by-youtube/' : ''}${encodeURIComponent(id)}`,
        { signal },
      ),
  })

export type SongMilestones =
  ApiSchemas['com.stelody.milestone.MilestoneDtos.History']
export const songMilestonesOptions = (id: string, videoId: string) =>
  infiniteQueryOptions({
    queryKey: ['songs', 'detail', id, 'milestones', videoId],
    initialPageParam: null as string | null,
    queryFn: ({ signal, pageParam }) => {
      const params = new URLSearchParams({ size: '20' })
      if (pageParam) params.set('cursor', pageParam)
      return apiClient.request<SongMilestones>(
        `/songs/${encodeURIComponent(id)}/milestones?${params}`,
        { signal, cache: 'no-store' },
      )
    },
    getNextPageParam: (last) =>
      last.hasNext ? (last.nextCursor ?? undefined) : undefined,
  })
