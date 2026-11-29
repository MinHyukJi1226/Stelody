import { matchPath } from 'react-router'

const titles: [string, string | undefined][] = [
  ['/', 'Stelody · 스텔라이브 노래를 한 곳에서'],
  ['/login', '로그인'],
  ['/privacy', '개인정보처리방침'],
  ['/terms', '이용약관'],
  ['/account/withdrawal', '회원 탈퇴'],
  ['/account', '계정 관리'],
  ['/search', '검색 결과'],
  ['/songs', '전체곡'],
  ['/songs/:songId', undefined],
  ['/members', '전체 멤버'],
  ['/members/:memberId', undefined],
  ['/library', '즐겨찾기'],
  ['/library/playlists', '내 플레이리스트'],
  ['/library/playlists/new', '새 플레이리스트'],
  ['/library/playlists/:playlistId/edit', '플레이리스트 이름 변경'],
  ['/library/playlists/:playlistId/youtube-export', 'YouTube 내보내기'],
  ['/library/playlists/:playlistId', undefined],
  ['/library/youtube', 'YouTube 연결 관리'],
]

export function pageTitle(pathname: string, notFound: boolean) {
  if (notFound) return '페이지를 찾을 수 없습니다'
  const route = titles.find(([path]) => matchPath(path, pathname))
  return route ? route[1] : '페이지를 찾을 수 없습니다'
}
