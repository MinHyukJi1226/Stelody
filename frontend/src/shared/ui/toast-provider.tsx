import { useCallback, useEffect, useState, useRef, type ReactNode } from 'react'
import { ToastContext, type ToastKind } from './toast-context'

export function ToastProvider({ children }: { children: ReactNode }) {
  const nextId = useRef(0)
  const [leaving, setLeaving] = useState(false)
  const [toast, setToast] = useState<{
    id: number
    message: string
    kind: ToastKind
  } | null>(null)
  const notify = useCallback((message: string, kind: ToastKind = 'success') => {
    setLeaving(false)
    setToast({ message, kind, id: ++nextId.current })
  }, [])
  useEffect(() => {
    if (!toast) return
    const duration = 2000
    const exit = window.setTimeout(() => setLeaving(true), duration)
    const timer = window.setTimeout(() => setToast(null), duration + 200)
    return () => {
      window.clearTimeout(exit)
      window.clearTimeout(timer)
    }
  }, [toast])
  return (
    <ToastContext value={notify}>
      {children}
      {toast && (
        <div
          key={toast.id}
          role={toast.kind === 'error' ? 'alert' : 'status'}
          className={`fixed toast-top ${leaving ? 'toast-leaving' : ''} z-50 w-[calc(100%-48px)] max-w-[420px] rounded-2xl border border-line bg-surface p-6 text-base leading-[1.5] shadow-lg ${toast.kind === 'error' ? 'text-error' : 'text-ink'}`}
        >
          {toast.message}
        </div>
      )}
    </ToastContext>
  )
}
