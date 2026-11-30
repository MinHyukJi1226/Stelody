import { useMediaQuery } from '@/shared/lib/use-media-query'
import {
  useCallback,
  useLayoutEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react'
import type { Song } from '@/features/songs/api'
import { Button } from '@/shared/ui/button'
import { HomeSongGrid } from './home-song-grid'

const arrowPosition =
  'absolute top-1/2 -translate-y-1/2 rounded-full shadow-md lg:top-[calc((100cqw-160px)*0.046875)]'

export function HomeSongCarousel({
  songs,
  label,
}: {
  songs: readonly Song[]
  label: string
}) {
  const desktop = useMediaQuery('(min-width:1024px)')
  const pageSize = 6
  return (
    <HomeCarousel
      key={String(desktop)}
      label={label}
      layout="home"
      scrollable
      itemsPerPage={desktop ? pageSize : undefined}
      itemCount={songs.length}
      pages={Array.from(
        { length: Math.ceil(songs.length / pageSize) },
        (_, index) => (
          <HomeSongGrid
            key={index}
            songs={songs.slice(index * pageSize, (index + 1) * pageSize)}
          />
        ),
      )}
    />
  )
}

export function HomeCarousel({
  pages,
  label,
  square = false,
  layout = 'compact',
  hasMore = false,
  loadingMore = false,
  onLoadMore,
  onBeforeNext,
  onPageChange,
  scrollable = false,
  lastPageFull = true,
  itemsPerPage,
  itemCount,
}: {
  pages: ReactNode[]
  label: string
  square?: boolean
  layout?: 'home' | 'compact'
  hasMore?: boolean
  loadingMore?: boolean
  onLoadMore?: () => Promise<boolean>
  onBeforeNext?: (targetPage: number) => Promise<boolean>
  onPageChange?: (page: number) => void
  scrollable?: boolean
  lastPageFull?: boolean
  itemsPerPage?: number | undefined
  itemCount?: number
}) {
  const [page, setPage] = useState(0)
  const [navigating, setNavigating] = useState(false)
  const [scrollRequest, setScrollRequest] = useState(0)
  const [bounds, setBounds] = useState({ start: true, end: pages.length <= 1 })
  const navigationPending = useRef(false)
  const viewport = useRef<HTMLDivElement>(null)
  const scrollTarget = useRef<number | null>(null)
  const pageCount = pages.length
  const currentPage = Math.min(page, Math.max(0, pageCount - 1))
  const continuous =
    scrollable && itemsPerPage !== undefined && itemCount !== undefined
  const offset = useCallback(
    (element: HTMLDivElement, target: number) => {
      const gap = continuous ? Number(element.dataset.gap ?? 0) : 0
      return Math.min(
        Math.max(0, continuous ? target : target * (element.clientWidth + gap)),
        Math.max(0, element.scrollWidth - element.clientWidth),
      )
    },
    [continuous],
  )
  function updateVisibleItems(element: HTMLDivElement) {
    if (!continuous) return
    const start = element.scrollLeft <= 1
    const end =
      element.scrollWidth - element.clientWidth - element.scrollLeft <= 1
    setBounds((previous) =>
      previous.start === start && previous.end === end
        ? previous
        : { start, end },
    )
    const bounds = element.getBoundingClientRect()
    element.querySelectorAll<HTMLElement>('article').forEach((item) => {
      const box = item.getBoundingClientRect()
      const hidden = box.left < bounds.left - 1 || box.right > bounds.right + 1
      item.inert = hidden
      item.setAttribute('aria-hidden', String(hidden))
    })
  }
  useLayoutEffect(() => {
    const element = viewport.current
    if (!continuous || !element) return
    const measure = () => {
      const grid = element.querySelector<HTMLElement>(
        '[data-carousel-content] > div',
      )
      const gap = grid ? parseFloat(getComputedStyle(grid).columnGap) || 0 : 0
      element.dataset.gap = String(gap)
      element.style.setProperty('--carousel-width', `${element.clientWidth}px`)
      element.style.setProperty('--carousel-gap', `${gap}px`)
      updateVisibleItems(element)
    }
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  })
  function changePage(
    next: number,
    fromScroll = false,
    direction = Math.sign(next - currentPage),
  ) {
    if (scrollable) {
      const element = viewport.current
      scrollTarget.current =
        continuous && element
          ? fromScroll
            ? Math.min(
                element.scrollLeft,
                next * (element.clientWidth + Number(element.dataset.gap ?? 0)),
              )
            : (scrollTarget.current ?? element.scrollLeft) +
              direction *
                (element.clientWidth + Number(element.dataset.gap ?? 0))
          : next
    }
    setPage(next)
    if (scrollable) setScrollRequest((request) => request + 1)
    onPageChange?.(next)
  }
  useLayoutEffect(() => {
    const element = viewport.current
    const target = scrollTarget.current
    if (!scrollable || !element || target === null) return
    const left = offset(element, target)
    if (continuous) scrollTarget.current = left
    if (Math.abs(element.scrollLeft - left) <= 1) {
      scrollTarget.current = null
      return
    }
    element.scrollTo({
      left,
      behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches
        ? 'instant'
        : 'smooth',
    })
  }, [
    currentPage,
    pageCount,
    scrollable,
    itemCount,
    continuous,
    offset,
    scrollRequest,
  ])

  const position =
    layout === 'home'
      ? square
        ? 'absolute top-1/2 -translate-y-1/2 rounded-full shadow-md lg:top-[calc((100cqw-160px)/15)]'
        : arrowPosition
      : scrollable
        ? 'absolute top-[calc((100cqw-16px)*0.140625)] -translate-y-1/2 rounded-full shadow-md md:top-[calc((100cqw-48px)*0.09375)] lg:top-[calc((100cqw-120px)*0.046875)]'
        : square
          ? 'absolute top-1/2 -translate-y-1/2 rounded-full shadow-md lg:top-[calc((100cqw-160px)/12)]'
          : arrowPosition

  async function nextPage(
    targetPage = continuous && !hasMore
      ? Math.min(currentPage + 1, pageCount - 1)
      : currentPage + 1,
    fromScroll = false,
  ) {
    if (navigationPending.current || (loadingMore && !scrollable)) return
    if (onBeforeNext) {
      navigationPending.current = true
      setNavigating(true)
      try {
        if (await onBeforeNext(targetPage))
          changePage(targetPage, fromScroll, 1)
      } finally {
        navigationPending.current = false
        setNavigating(false)
      }
      return
    }
    if (currentPage < pageCount - 1 || (continuous && !bounds.end))
      changePage(targetPage, fromScroll, 1)
    else if ((await onLoadMore?.()) && lastPageFull) changePage(currentPage + 1)
  }

  return (
    <div className="@container relative min-w-0">
      <div
        ref={viewport}
        className={
          scrollable
            ? `overflow-x-auto overflow-y-hidden overscroll-x-contain snap-x snap-mandatory [scrollbar-width:none] [&::-webkit-scrollbar]:hidden${continuous ? ' [&_article]:snap-start' : ''}`
            : 'overflow-hidden'
        }
        tabIndex={scrollable ? 0 : undefined}
        role={scrollable ? 'group' : undefined}
        aria-label={scrollable ? `${label} 가로 스크롤` : undefined}
        onWheel={
          scrollable
            ? () => {
                scrollTarget.current = null
              }
            : undefined
        }
        onTouchStart={
          scrollable
            ? () => {
                scrollTarget.current = null
              }
            : undefined
        }
        onScroll={
          scrollable
            ? (event) => {
                const element = event.currentTarget
                updateVisibleItems(element)
                if (scrollTarget.current !== null) {
                  if (
                    Math.abs(
                      element.scrollLeft -
                        offset(element, scrollTarget.current),
                    ) <= 1
                  )
                    scrollTarget.current = null
                  else return
                }
                const next =
                  continuous &&
                  !hasMore &&
                  element.scrollLeft >=
                    element.scrollWidth - element.clientWidth - 1
                    ? pageCount - 1
                    : continuous
                      ? Math.max(
                          0,
                          Math.ceil(
                            (element.scrollLeft - 1) /
                              (element.clientWidth +
                                Number(element.dataset.gap ?? 0)),
                          ),
                        )
                      : Math.round(element.scrollLeft / element.clientWidth)
                if (
                  next >= pageCount ||
                  (next === pageCount - 1 && hasMore && !lastPageFull)
                ) {
                  void nextPage(next, true)
                  return
                }
                if (next !== currentPage) {
                  setPage(next)
                  onPageChange?.(next)
                }
              }
            : undefined
        }
      >
        <div
          className="flex items-start transition-transform duration-500 ease-in-out motion-reduce:transition-none"
          style={
            scrollable
              ? undefined
              : { transform: `translateX(-${currentPage * 100}%)` }
          }
        >
          {pages.map((content, index) => (
            <div
              key={index}
              className={`w-full min-w-0 shrink-0${scrollable ? ' snap-start' : ''}${continuous ? ' overflow-clip' : ''}`}
              style={
                continuous
                  ? {
                      width:
                        !hasMore && index === pageCount - 1
                          ? `calc((var(--carousel-width) + var(--carousel-gap)) * ${(((itemCount! - 1) % itemsPerPage!) + 1) / itemsPerPage!} - var(--carousel-gap))`
                          : 'calc(var(--carousel-width) + var(--carousel-gap))',
                    }
                  : undefined
              }
              inert={!continuous && index !== currentPage}
              aria-hidden={continuous ? undefined : index !== currentPage}
            >
              <div
                data-carousel-content
                style={
                  continuous ? { width: 'var(--carousel-width)' } : undefined
                }
              >
                {content}
              </div>
            </div>
          ))}
          {scrollable && hasMore && (
            <div
              className="grid w-full min-w-0 shrink-0 snap-start place-items-center self-stretch"
              aria-hidden="true"
            >
              <span className="text-sm text-muted">노래 불러오는 중…</span>
            </div>
          )}
        </div>
      </div>
      {(pageCount > 1 || hasMore) && (
        <>
          {(continuous ? !bounds.start : currentPage > 0) && (
            <Button
              size="icon"
              className={`${position} left-1 size-9 -translate-x-1/2`}
              aria-label={`${label} 이전 곡 보기`}
              disabled={navigating}
              onClick={() =>
                changePage(Math.max(0, currentPage - 1), false, -1)
              }
            >
              <svg
                width="18"
                height="18"
                viewBox="0 0 24 24"
                fill="none"
                aria-hidden="true"
              >
                <path
                  d="m15 5-7 7 7 7"
                  stroke="currentColor"
                  strokeWidth="2"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            </Button>
          )}
          {((continuous ? !bounds.end : currentPage < pageCount - 1) ||
            hasMore) && (
            <Button
              size="icon"
              className={`${position} right-1 size-9 translate-x-1/2`}
              aria-label={`${label} 다음 곡 보기`}
              disabled={loadingMore || navigating}
              onClick={() => void nextPage()}
            >
              <svg
                width="18"
                height="18"
                viewBox="0 0 24 24"
                fill="none"
                aria-hidden="true"
              >
                <path
                  d="m9 5 7 7-7 7"
                  stroke="currentColor"
                  strokeWidth="2"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            </Button>
          )}
          <p className="sr-only" aria-live="polite" aria-atomic="true">
            {label} {currentPage + 1} / {pageCount}페이지
          </p>
        </>
      )}
    </div>
  )
}
