import { infiniteQueryOptions, queryOptions } from '@tanstack/react-query'
import { apiClient } from '@/shared/api/client'
import type { ApiSchemas, SongPage } from '@/shared/api/types'
import {
  defaultMemberSongFilters,
  type MemberSongFilters,
} from './song-filters'

type MemberPage = ApiSchemas['com.stelody.member.dto.MemberDtos.Page']
export type MemberDetail =
  ApiSchemas['com.stelody.member.dto.MemberDtos.Detail']

export const memberDetailOptions = (id: string) =>
  queryOptions({
    queryKey: ['members', 'detail', id],
    queryFn: ({ signal }) =>
      apiClient.request<MemberDetail>(
        `/members/${/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id) ? '' : 'by-slug/'}${encodeURIComponent(id)}`,
        { signal },
      ),
  })

type MemberSongPage = Omit<SongPage, 'items'> & {
  items: (SongPage['items'][number] & {
    videoVersion?: '3D' | 'STANDARD'
  })[]
}

export const memberSongsOptions = (
  id: string,
  filters: MemberSongFilters,
  size = 20,
) =>
  infiniteQueryOptions({
    queryKey: ['members', 'detail', id, 'songs', filters, size],
    initialPageParam: null as string | null,
    queryFn: ({ pageParam, signal }) => {
      const params = new URLSearchParams({
        type: filters.type,
        participation:
          filters.participation ??
          (filters.multipleParticipants ? 'MULTIPLE' : 'ALL'),
        sort: filters.sort,
        size: String(size),
      })
      if (filters.videoVersion) params.set('videoVersion', filters.videoVersion)
      if (pageParam) params.set('cursor', pageParam)
      return apiClient.request<MemberSongPage>(
        `/members/${encodeURIComponent(id)}/songs?${params}`,
        { signal },
      )
    },
    getNextPageParam: (last, _pages, _lastParam, pageParams) =>
      last.hasNext && last.nextCursor && !pageParams.includes(last.nextCursor)
        ? last.nextCursor
        : undefined,
  })

export const homeMembersOptions = infiniteQueryOptions({
  queryKey: ['members', 'home'],
  initialPageParam: null as string | null,
  queryFn: ({ pageParam, signal }) => {
    const params = new URLSearchParams({ status: 'ALL', size: '50' })
    if (pageParam) params.set('cursor', pageParam)
    return apiClient.request<MemberPage>(`/members?${params}`, { signal })
  },
  getNextPageParam: (last, _pages, _lastParam, pageParams) =>
    last.hasNext && last.nextCursor && !pageParams.includes(last.nextCursor)
      ? last.nextCursor
      : undefined,
})

export const memberThreeDCountOptions = (id: string) => {
  const options = memberSongsOptions(
    id,
    { ...defaultMemberSongFilters, videoVersion: '3D' },
    1,
  )
  return {
    ...options,
    select: (data: { pages: MemberSongPage[] }) => data.pages[0]?.totalCount,
  }
}
