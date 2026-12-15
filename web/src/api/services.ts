import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type Schemas, unwrap } from './client'

export type ServiceType = Schemas['ServiceTypeView']
export type ServiceTypeRequest = Schemas['ServiceTypeRequest']
export type ServiceItem = Schemas['ServiceView']
export type ServiceStatus = ServiceItem['status']

export function useServiceTypes(includeArchived = false) {
  return useQuery({
    queryKey: ['service-types', includeArchived],
    queryFn: () => unwrap(api.GET('/api/v1/service-types', { params: { query: { includeArchived } } })),
    staleTime: 5 * 60_000,
  })
}

export function useProjectServices(projectId: string, enabled = true) {
  return useQuery({
    queryKey: ['services', projectId],
    queryFn: () =>
      unwrap(api.GET('/api/v1/projects/{projectId}/services', { params: { path: { projectId } } })),
    enabled: enabled && !!projectId,
  })
}

/** Замовники для вибору в послузі проєкту без замовника (з client.create — усі замовники компанії). */
export function useCustomerOptions(projectId: string, enabled = true) {
  return useQuery({
    queryKey: ['customer-options', projectId],
    queryFn: () =>
      unwrap(api.GET('/api/v1/projects/{projectId}/customer-options', { params: { path: { projectId } } })),
    enabled: enabled && !!projectId,
  })
}

/** Послуги замовника на видимих проєктах (вкладка «Замовники»). */
export function useCustomerServices(customerId?: string) {
  return useQuery({
    queryKey: ['services', 'customer', customerId],
    queryFn: () => unwrap(api.GET('/api/v1/customers/{id}/services', { params: { path: { id: customerId! } } })),
    enabled: !!customerId,
  })
}

/** Прогрес послуги з рапортів: виконано / залишок / % від обсягу за договором. */
export function useServiceProgress(id: string | undefined, enabled = true) {
  return useQuery({
    queryKey: ['services', 'progress', id],
    queryFn: () => unwrap(api.GET('/api/v1/services/{id}/progress', { params: { path: { id: id! } } })),
    enabled: !!id && enabled,
  })
}

function useInvalidate(key: string) {
  const client = useQueryClient()
  return () => client.invalidateQueries({ queryKey: [key] })
}

/** Послуга змінює й головну задачу — оновлюємо обидва списки. */
function useInvalidateServices() {
  const client = useQueryClient()
  return () => {
    void client.invalidateQueries({ queryKey: ['services'] })
    void client.invalidateQueries({ queryKey: ['tasks'] })
    // Послуга з робочою одиницею — смуга в календарі
    void client.invalidateQueries({ queryKey: ['plan'] })
  }
}

export function useSaveServiceType() {
  const client = useQueryClient()
  const invalidate = () => {
    void client.invalidateQueries({ queryKey: ['service-types'] })
    void client.invalidateQueries({ queryKey: ['task-types'] })
  }
  return useMutation({
    mutationFn: ({ id, body }: { id?: string; body: ServiceTypeRequest }) =>
      id
        ? unwrap(api.PUT('/api/v1/service-types/{id}', { params: { path: { id } }, body }))
        : unwrap(api.POST('/api/v1/service-types', { body })),
    onSuccess: invalidate,
  })
}

export function useArchiveServiceType() {
  const invalidate = useInvalidate('service-types')
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ id, restore }: { id: string; restore?: boolean }) =>
      restore
        ? unwrap(api.POST('/api/v1/service-types/{id}/restore', { params: { path: { id } } }))
        : unwrap(api.POST('/api/v1/service-types/{id}/archive', { params: { path: { id } } })),
    // Тип головної задачі архівується / відновлюється разом з типом послуги
    onSuccess: () => {
      void invalidate()
      void client.invalidateQueries({ queryKey: ['task-types'] })
    },
  })
}

export function useCreateService(projectId: string) {
  const invalidate = useInvalidateServices()
  return useMutation({
    mutationFn: (body: Schemas['ServiceCreateRequest']) =>
      unwrap(api.POST('/api/v1/projects/{projectId}/services', { params: { path: { projectId } }, body })),
    onSuccess: invalidate,
  })
}

export function useUpdateService() {
  const invalidate = useInvalidateServices()
  return useMutation({
    mutationFn: ({ id, body }: { id: string; body: Schemas['ServiceUpdateRequest'] }) =>
      unwrap(api.PUT('/api/v1/services/{id}', { params: { path: { id } }, body })),
    onSuccess: invalidate,
  })
}

export type ServiceAction = 'start' | 'complete' | 'reopen'

export function useServiceAction() {
  const invalidate = useInvalidateServices()
  return useMutation({
    mutationFn: ({
      id,
      action,
      closingValues,
    }: {
      id: string
      action: ServiceAction
      closingValues?: Record<string, unknown>
    }) => {
      const options = { params: { path: { id } } }
      switch (action) {
        case 'start':
          return unwrap(api.POST('/api/v1/services/{id}/start', options))
        case 'complete':
          return unwrap(api.POST('/api/v1/services/{id}/complete', { ...options, body: { closingValues } }))
        default:
          return unwrap(api.POST('/api/v1/services/{id}/reopen', options))
      }
    },
    onSuccess: invalidate,
  })
}

export function useCancelService() {
  const invalidate = useInvalidateServices()
  return useMutation({
    mutationFn: ({ id, reason }: { id: string; reason: string }) =>
      unwrap(api.POST('/api/v1/services/{id}/cancel', { params: { path: { id } }, body: { reason } })),
    onSuccess: invalidate,
  })
}
