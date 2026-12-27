import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { Icon } from './Icon'

/** CSS и React используют один и тот же порог. При смене режима заменяем экземпляр формы. */
export function useCompact(limit: number) {
  const query = '(max-width: ' + limit + 'px)'
  const [small, set] = useState(() => matchMedia(query).matches)
  useLayoutEffect(() => {
    const mq = matchMedia(query)
    const update = () => set(mq.matches)
    update()
    mq.addEventListener('change', update)
    return () => mq.removeEventListener('change', update)
  }, [query])
  return small
}

/** Нативный dialog блокирует фон. До завершения выхода фокус остаётся внутри. */
export function Drawer({
  mode,
  children,
  close,
}: {
  mode: 'filters' | 'menu'
  children: ReactNode
  close: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const title = mode === 'menu' ? 'Меню' : 'Фильтры каталога'
  useLayoutEffect(() => {
    const dialog = ref.current!
    const trigger = document.activeElement as HTMLElement
    dialog.showModal()
    dialog.querySelector('button')?.focus()
    return () => {
      dialog.close()
      // После смены ширины новое поле появляется только после фиксации разметки.
      queueMicrotask(() => {
        if (trigger?.isConnected && trigger.offsetWidth) trigger.focus({ preventScroll: true })
        else
          document
            .querySelector<HTMLElement>(mode === 'filters' ? '#filters select' : 'aside nav a.active')
            ?.focus()
      })
    }
  }, [mode])
  useEffect(() => {
    const view = window.visualViewport
    function resize() {
      ref.current?.style.setProperty('--viewport', (view?.height || innerHeight) + 'px')
    }
    resize()
    view?.addEventListener('resize', resize)
    return () => view?.removeEventListener('resize', resize)
  }, [])
  function dismiss() {
    const dialog = ref.current!
    if (dialog.classList.contains('closing')) return
    dialog.classList.add('closing')
    const animations = dialog.getAnimations({ subtree: true })
    // Смена настройки движения прерывает переходы. Оба исхода завершают закрытие.
    Promise.allSettled(animations.map((a) => a.finished)).then(() => {
      if (dialog.open) close()
    })
  }
  return (
    <dialog
      aria-label={title}
      ref={ref}
      data-mode={mode}
      onCancel={(e) => {
        e.preventDefault()
        dismiss()
      }}
      onClick={(e) => {
        if (e.target === ref.current) dismiss()
      }}
      onKeyDown={(e) => {
        // Обрабатываем Escape до отложенного cancel, чтобы второй Escape не закрыл уже новую панель.
        if (e.key === 'Escape') {
          e.preventDefault()
          dismiss()
          return
        }
        if (e.key !== 'Tab') return
        const items = Array.from(
          ref.current!.querySelectorAll<HTMLElement>('a,button:enabled,input:enabled,select:enabled'),
        ).filter((el) => el.offsetWidth)
        const start = items[0],
          end = items[items.length - 1]
        if (document.activeElement === (e.shiftKey ? start : end)) {
          e.preventDefault()
          ;(e.shiftKey ? end : start).focus()
        }
      }}
    >
      <div id="surface">
        <div className="drawerTitle">
          <strong>{title}</strong>
          <button onClick={dismiss} aria-label="Закрыть">
            <Icon name="close" />
          </button>
        </div>
        {children}
      </div>
    </dialog>
  )
}
