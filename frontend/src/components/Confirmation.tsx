import type { ReactNode } from 'react'
import { Icon } from './Icon'

/** Только результат записи. Живую область сохраняем при обновлении соседнего списка. */
export function Confirmation({ children }: { children?: ReactNode }) {
  if (!children) return null
  return (
    <div id="status" role="status" className={children ? 'shown' : ''}>
      {children && (
        <>
          <Icon name="check" />
          {children}
        </>
      )}
    </div>
  )
}
