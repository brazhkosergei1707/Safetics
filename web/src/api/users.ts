import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type Schemas, unwrap } from './client'

export type CompanyUser = Schemas['CompanyUserView']

export function useUsers() {
  return useQuery({ queryKey: ['users'], queryFn: () => unwrap(api.GET('/api/v1/users')) })
}

function useInvalidate() {
  const client = useQueryClient()
  return () =>
    Promise.all([
      client.invalidateQueries({ queryKey: ['users'] }),
      client.invalidateQueries({ queryKey: ['members'] }),
      client.invalidateQueries({ queryKey: ['personnel'] }),
    ])
}

export function useAddUser() {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: (body: Schemas['AddUserRequest']) => unwrap(api.POST('/api/v1/users', { body })),
    onSuccess: invalidate,
  })
}

export function useChangeRole() {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: ({ userId, role }: { userId: string; role: string }) =>
      unwrap(api.PUT('/api/v1/users/{userId}/role', { params: { path: { userId } }, body: { role } })),
    onSuccess: invalidate,
  })
}

export function useSetUserEnabled() {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: ({ userId, enabled }: { userId: string; enabled: boolean }) =>
      enabled
        ? unwrap(api.POST('/api/v1/users/{userId}/enable', { params: { path: { userId } } }))
        : unwrap(api.POST('/api/v1/users/{userId}/disable', { params: { path: { userId } } })),
    onSuccess: invalidate,
  })
}

// ---------------------------------------------------------------- картка людини

export type UserProject = Schemas['UserProjectView']
export type MemberAccess = Schemas['MemberAccessView']

export function useUser(userId: string | undefined) {
  return useQuery({
    queryKey: ['users', 'one', userId],
    queryFn: () => unwrap(api.GET('/api/v1/users/{userId}', { params: { path: { userId: userId! } } })),
    enabled: !!userId,
  })
}

export function useSaveUser() {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: ({ userId, body }: { userId: string; body: Schemas['UserUpdateRequest'] }) =>
      unwrap(api.PUT('/api/v1/users/{userId}', { params: { path: { userId } }, body })),
    onSuccess: invalidate,
  })
}

/** Відкрити вхід: телефон (якщо його ще немає) і / або пароль. */
export function useSetLogin() {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: ({ userId, phone, password }: { userId: string; phone?: string; password?: string }) =>
      unwrap(api.PUT('/api/v1/users/{userId}/login', { params: { path: { userId } }, body: { phone, password } })),
    onSuccess: invalidate,
  })
}

export function useUserProjects(userId: string | undefined) {
  return useQuery({
    queryKey: ['users', 'projects', userId],
    queryFn: () => unwrap(api.GET('/api/v1/users/{userId}/projects', { params: { path: { userId: userId! } } })),
    enabled: !!userId,
  })
}

export function useUserProjectAction() {
  const invalidate = useInvalidate()
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ userId, projectId, remove }: { userId: string; projectId: string; remove?: boolean }) =>
      remove
        ? unwrap(api.DELETE('/api/v1/users/{userId}/projects/{projectId}', { params: { path: { userId, projectId } } }))
        : unwrap(api.POST('/api/v1/users/{userId}/projects', { params: { path: { userId } }, body: { projectId } })),
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ['projects'] })
      return invalidate()
    },
  })
}

export function useMemberAccess(userId: string | undefined) {
  return useQuery({
    queryKey: ['members', 'access', userId],
    queryFn: () => unwrap(api.GET('/api/v1/members/{userId}/access', { params: { path: { userId: userId! } } })),
    enabled: !!userId,
  })
}

export function useSaveMemberAccess() {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: ({ userId, extraRoles, allProjects }: { userId: string; extraRoles: string[]; allProjects: boolean }) =>
      unwrap(api.PUT('/api/v1/members/{userId}/access', { params: { path: { userId } }, body: { extraRoles, allProjects } })),
    onSuccess: invalidate,
  })
}
