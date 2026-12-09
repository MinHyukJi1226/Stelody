import './playlist-dialog.css'
import { useEffect, useId, useRef, useState } from 'react'
import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query'
import { Button } from '@/shared/ui/button'
import { Dialog } from '@/shared/ui/dialog'
import { StatePanel } from '@/shared/ui/state-panel'
import { useToast } from '@/shared/ui/toast-context'
import { ApiError } from '@/shared/api/errors'
import { PlaylistNameForm } from './playlist-name-form'
import {
  playlistErrorMessage,
  playlistKeys,
  playlistListOptions,
} from './queries'
import { usePlaylistWrite } from './use-playlist-write'
import type { Playlist } from './api'

function PlaylistOption({
  playlist,
  disabled,
  onAdd,
}: {
  playlist: Playlist
  disabled: boolean
  onAdd: (playlist: Playlist) => Promise<void>
}) {
  const [saving, setSaving] = useState(false)
  async function add() {
    if (disabled || saving) return
    setSaving(true)
    try {
      await onAdd(playlist)
    } finally {
      setSaving(false)
    }
  }
  return (
    <div
      className={`playlist-option flex w-full shrink-0 items-center justify-between gap-3 rounded-xl border px-3.5 py-3 ${playlist.containsSong ? 'playlist-option-added' : ''}`}
    >
      <div className="grid min-w-0 flex-1 gap-1">
        <h3 className="text-[15px] font-bold leading-6 wrap-anywhere md:text-base">
          {playlist.name}
        </h3>
        <p className="text-xs text-muted">
          {playlist.containsSong
            ? '이미 담긴 곡'
            : playlist.containsSong === null
              ? '확인 필요'
              : '플레이리스트'}
        </p>
      </div>
      <Button
        className={`min-h-0 rounded-lg px-3 py-2 text-[13px] enabled:cursor-pointer ${playlist.containsSong === false ? 'playlist-dialog-primary' : 'playlist-dialog-tint'}`}
        variant={playlist.containsSong === false ? 'primary' : 'secondary'}
        disabled={disabled || saving || playlist.containsSong !== false}
        aria-label={`${playlist.name} ${playlist.containsSong ? '추가됨' : playlist.containsSong === null ? '확인 필요' : '추가하기'}`}
        aria-busy={saving}
        onClick={() => void add()}
      >
        {playlist.containsSong
          ? '추가됨'
          : playlist.containsSong === null
            ? '확인 필요'
            : saving
              ? '저장 중…'
              : '+ 추가'}
      </Button>
    </div>
  )
}

export function PlaylistPicker({
  userId,
  songId,
  returnTo,
  onClose,
}: {
  userId: string
  songId: string
  returnTo: string
  onClose: () => void
}) {
  const [creating, setCreating] = useState(false)
  const [closing, setClosing] = useState(false)
  const closeTimer = useRef<ReturnType<typeof setTimeout> | undefined>(
    undefined,
  )
  useEffect(() => () => clearTimeout(closeTimer.current), [])
  function close() {
    if (closeTimer.current !== undefined) return
    setClosing(true)
    closeTimer.current = setTimeout(
      onClose,
      window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : 180,
    )
  }
  const [formBusy, setFormBusy] = useState(false)
  const [error, setError] = useState<string>()
  const client = useQueryClient()
  const query = useInfiniteQuery({
    ...playlistListOptions(userId, songId),
    staleTime: 0,
  })
  const action = usePlaylistWrite(userId, returnTo)
  const notify = useToast()
  const titleId = useId()
  const items = [
    ...new Map(
      query.data?.pages.flatMap((p) => p.items).map((p) => [p.id, p]) ?? [],
    ).values(),
  ]
  const busy = action.pending || formBusy
  const denied =
    query.error instanceof ApiError && [403, 404].includes(query.error.status)
  const retry = () =>
    query.error instanceof ApiError && query.error.status === 400
      ? client.resetQueries({
          queryKey: playlistKeys.list(userId, songId),
          exact: true,
        })
      : query.isFetchNextPageError
        ? query.fetchNextPage()
        : query.refetch()
  async function add(playlist: Playlist) {
    setError(undefined)
    try {
      const saved = await action.write({ kind: 'add', playlist, songId })
      if (saved) {
        notify('플레이리스트에 추가했어요.')
        close()
      }
    } catch (failure) {
      setError(playlistErrorMessage(failure))
    }
  }
  return (
    <Dialog
      labelledBy={titleId}
      busy={busy || closing}
      onDismiss={close}
      className={`playlist-dialog ${closing ? 'playlist-dialog-closing' : ''} w-[calc(100vw-32px)] max-w-[480px] ${creating ? 'overflow-x-hidden overflow-y-auto' : 'overflow-hidden'} p-[18px] md:p-6`}
    >
      <div
        key={creating ? 'create' : 'select'}
        inert={closing}
        className={
          creating
            ? 'playlist-dialog-content flex flex-col gap-5'
            : 'playlist-dialog-content flex max-h-[calc(100dvh-90px)] min-h-0 flex-col gap-3'
        }
      >
        <div className="flex w-full shrink-0 items-center gap-3">
          <h2
            id={titleId}
            className={`min-w-0 flex-1 break-words font-bold leading-[1.5] text-[19px] md:text-[22px]`}
          >
            {creating ? '새 플레이리스트' : '플레이리스트에 추가'}
          </h2>
          {!creating && (
            <Button
              className="min-h-0 rounded-lg border-0 bg-transparent p-2 text-[13px] text-muted enabled:cursor-pointer"
              aria-label="닫기"
              disabled={busy || closing}
              onClick={close}
            >
              닫기
            </Button>
          )}
        </div>
        {creating ? (
          <PlaylistNameForm
            userId={userId}
            songId={songId}
            returnTo={returnTo}
            modal
            busyChanged={setFormBusy}
            onCancel={() => setCreating(false)}
            onDone={close}
          />
        ) : (
          <>
            <p className="text-[13px] text-muted">
              추가할 플레이리스트를 선택하세요.
            </p>
            <div className="flex min-h-0 flex-1 flex-col items-start gap-3 overflow-y-auto">
              {error && (
                <p role="alert" className="text-sm text-error">
                  {error}
                </p>
              )}
              {query.isPending ? (
                <p role="status">플레이리스트 불러오는 중…</p>
              ) : denied ? (
                <StatePanel title="이 목록에 접근할 수 없습니다" />
              ) : query.isError && !items.length ? (
                <StatePanel
                  title="플레이리스트를 불러오지 못했어요"
                  onRetry={() => void retry()}
                />
              ) : (
                <>
                  {!items.length && (
                    <p className="text-sm leading-[1.5] text-muted">
                      아직 만든 플레이리스트가 없습니다.
                    </p>
                  )}
                  {items.map((playlist) => (
                    <PlaylistOption
                      key={playlist.id}
                      playlist={playlist}
                      disabled={busy || closing || query.isFetching}
                      onAdd={add}
                    />
                  ))}
                  {query.isError && items.length > 0 && (
                    <StatePanel
                      title="목록을 갱신하지 못했어요"
                      onRetry={() => void retry()}
                    />
                  )}
                  {query.hasNextPage && !query.isError && (
                    <Button
                      onClick={() => void query.fetchNextPage()}
                      disabled={busy || closing || query.isFetching}
                    >
                      목록 더 보기
                    </Button>
                  )}
                </>
              )}
            </div>
            {!denied && (
              <Button
                className="playlist-dialog-tint min-h-11 w-full shrink-0 rounded-lg p-3 text-[13px] enabled:cursor-pointer"
                disabled={busy || closing}
                onClick={() => setCreating(true)}
              >
                ＋ 새 플레이리스트
              </Button>
            )}
          </>
        )}
      </div>
    </Dialog>
  )
}
