import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { useSession } from './auth'
import { api, type Schemas, unwrap } from './client'

export type Role = Schemas['RoleView']
export type RoleName = Schemas['RoleNameView']
export type PermissionInfo = Schemas['PermissionView']
export type RoleRequest = Schemas['RoleRequest']

/** Стандартні ролі за видом; власні ролі компанії мають base_code однієї з них. */
export const OFFICE_BASES = ['admin', 'director', 'head_manager', 'manager']
export const PORTAL_BASES = ['client_rep', 'client_manager']

/** Групи дозволів у порядку показу. */
export const PERMISSION_GROUPS = [
  'company',
  'customers',
  'projects',
  'people',
  'equipment',
  'services',
  'work',
  'reports',
  'items',
  'warehouse',
  'monthly',
] as const

export function useRoles(enabled = true) {
  return useQuery({ queryKey: ['roles'], queryFn: () => unwrap(api.GET('/api/v1/roles')), enabled })
}

export function usePermissionCatalog(enabled = true) {
  return useQuery({ queryKey: ['permissions'], queryFn: () => unwrap(api.GET('/api/v1/permissions')), enabled })
}

/** Назви ролей компанії — для показу будь-де (зокрема власних ролей). */
export function useRoleNames(enabled = true) {
  return useQuery({
    queryKey: ['roles', 'names'],
    queryFn: () => unwrap(api.GET('/api/v1/role-names')),
    enabled,
    staleTime: 5 * 60_000,
  })
}

/** Назва ролі: стандартна — з перекладу, власна — з компанії. */
export function useRoleLabel() {
  const { t, i18n } = useTranslation()
  const { data: session } = useSession()
  const names = useRoleNames(!!session?.company)
  return (code?: string | null) => {
    if (!code) return ''
    if (i18n.exists(`roles.${code}`)) return t(`roles.${code}`)
    return names.data?.find((r) => r.code === code)?.name ?? code
  }
}

function useInvalidateRoles() {
  const client = useQueryClient()
  return () => {
    void client.invalidateQueries({ queryKey: ['roles'] })
    void client.invalidateQueries({ queryKey: ['users'] })
  }
}

export function useSaveRole() {
  const invalidate = useInvalidateRoles()
  return useMutation({
    mutationFn: ({ id, body }: { id?: string; body: RoleRequest }) =>
      id
        ? unwrap(api.PUT('/api/v1/roles/{id}', { params: { path: { id } }, body }))
        : unwrap(api.POST('/api/v1/roles', { body })),
    onSuccess: invalidate,
  })
}

export function useDeleteRole() {
  const invalidate = useInvalidateRoles()
  return useMutation({
    mutationFn: (id: string) => unwrap(api.DELETE('/api/v1/roles/{id}', { params: { path: { id } } })),
    onSuccess: invalidate,
  })
}
