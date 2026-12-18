import { Navigate } from 'react-router'

/** Старий екран «Ролі» — тепер вкладка «Ролі» на екрані «Користувачі». */
export function RolesPage() {
  return <Navigate to="/users?tab=roles" replace />
}
