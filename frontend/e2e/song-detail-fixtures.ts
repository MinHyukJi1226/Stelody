import type { SongDetail } from '../src/features/songs/detail-queries'
import { makeSong } from './fixtures'

export const song = makeSong(1, {
  title: '테스트 커버',
  viewCount: 124800,
  thumbnailUrl: null,
  work: {
    id: '00000000-0000-4000-8000-000000000200',
    title: '원곡 제목',
    artists: [
      { id: '00000000-0000-4000-8000-000000000201', name: '원곡 가수' },
    ],
  },
})
export const detail: SongDetail = {
  song,
  representativeVideo: {
    id: '00000000-0000-4000-8000-000000000300',
    youtubeId: 'aB12cd-E_34',
    url: 'https://www.youtube.com/watch?v=aB12cd-E_34',
    kind: 'OFFICIAL_COVER',
    embeddable: true,
  },
  karaoke: [
    { provider: 'TJ', status: 'REGISTERED', number: '00123' },
    { provider: 'KY', status: 'NOT_LISTED', number: null },
  ],
  links: [{ platform: 'Spotify', url: 'https://open.spotify.com/track/test' }],
  searchHelp: {
    visibility: 'DIFFICULT',
    recommendedQuery: '테스트 멤버 & 노래',
    checkedAt: null,
  },
  relatedSongs: [
    makeSong(2, {
      title: '관련 커버',
      work: song.work,
      participants: [
        {
          ...song.participants[0]!,
          id: '00000000-0000-4000-8000-000000000098',
          name: '다른 멤버',
        },
      ],
    }),
    makeSong(3, {
      title: '협업 커버',
      work: song.work,
      multipleParticipants: true,
      participants: [
        ...song.participants,
        {
          ...song.participants[0]!,
          id: '00000000-0000-4000-8000-000000000097',
          name: '협업 멤버',
        },
      ],
    }),
  ],
  workResources: {
    workId: song.work!.id,
    links: [
      {
        platform: 'YouTube',
        url: 'https://www.youtube.com/watch?v=origin12345',
      },
    ],
    karaoke: [{ provider: 'TJ', status: 'REGISTERED', number: '00999' }],
  },
}
