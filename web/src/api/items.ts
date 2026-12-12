import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import i18n from 'i18next'
import { api, type Schemas, unwrap } from './client'

export type ItemType = Schemas['ItemTypeView']
export type ItemTypeRequest = Schemas['ItemTypeRequest']
export type Item = Schemas['ItemView']
export type ItemDetail = Schemas['ItemDetail']
export type LookupList = Schemas['LookupListView']
export type LookupValue = Schemas['LookupValueView']
export type ReportItem = Schemas['ReportItemView']
export type ReportItemRequest = Schemas['ReportItemRequest']

/** Фільтри реєстру елементів (і експорту). */
export interface ItemFilter {
  typeId?: string
  projectId?: string
  serviceId?: string
  taskId?: string
  status?: string
  from?: string
  to?: string
  field?: string
  value?: string
  q?: string
}

export function useLookupLists(enabled = true) {
  return useQuery({
    queryKey: ['lookup-lists'],
    queryFn: () => unwrap(api.GET('/api/v1/lookup-lists')),
    enabled,
    staleTime: 5 * 60_000,
  })
}

export function useItemTypes(includeArchived = false, enabled = true) {
  return useQuery({
    queryKey: ['item-types', includeArchived],
    queryFn: () => unwrap(api.GET('/api/v1/item-types', { params: { query: { includeArchived } } })),
    enabled,
    staleTime: 5 * 60_000,
  })
}

export function useItems(filter: ItemFilter, page: { limit: number; offset: number }, enabled = true) {
  return useQuery({
    queryKey: ['items', 'list', filter, page],
    queryFn: () => unwrap(api.GET('/api/v1/items', { params: { query: { ...filter, ...page } } })),
    enabled,
    placeholderData: keepPreviousData,
  })
}

export function useItem(id: string | undefined) {
  return useQuery({
    queryKey: ['items', 'detail', id],
    queryFn: () => unwrap(api.GET('/api/v1/items/{id}', { params: { path: { id: id! } } })),
    enabled: !!id,
  })
}

function useInvalidate(...keys: string[]) {
  const client = useQueryClient()
  return () => {
    for (const key of keys) void client.invalidateQueries({ queryKey: [key] })
  }
}

export function useSaveItemType() {
  const invalidate = useInvalidate('item-types')
  return useMutation({
    mutationFn: ({ id, body }: { id?: string; body: ItemTypeRequest }) =>
      id
        ? unwrap(api.PUT('/api/v1/item-types/{id}', { params: { path: { id } }, body }))
        : unwrap(api.POST('/api/v1/item-types', { body })),
    onSuccess: invalidate,
  })
}

export function useArchiveItemType() {
  const invalidate = useInvalidate('item-types')
  return useMutation({
    mutationFn: ({ id, restore }: { id: string; restore?: boolean }) =>
      restore
        ? unwrap(api.POST('/api/v1/item-types/{id}/restore', { params: { path: { id } } }))
        : unwrap(api.POST('/api/v1/item-types/{id}/archive', { params: { path: { id } } })),
    onSuccess: invalidate,
  })
}

export function useSaveLookupList() {
  const invalidate = useInvalidate('lookup-lists')
  return useMutation({
    mutationFn: ({ id, body }: { id?: string; body: Schemas['LookupListRequest'] }) =>
      id
        ? unwrap(api.PUT('/api/v1/lookup-lists/{id}', { params: { path: { id } }, body }))
        : unwrap(api.POST('/api/v1/lookup-lists', { body })),
    onSuccess: invalidate,
  })
}

export function useSaveLookupValue() {
  const invalidate = useInvalidate('lookup-lists')
  return useMutation({
    mutationFn: ({ listId, valueId, body }: { listId: string; valueId?: string; body: Schemas['LookupValueRequest'] }) =>
      valueId
        ? unwrap(api.PUT('/api/v1/lookup-values/{id}', { params: { path: { id: valueId } }, body }))
        : unwrap(api.POST('/api/v1/lookup-lists/{id}/values', { params: { path: { id: listId } }, body })),
    onSuccess: invalidate,
  })
}

/** Новий елемент із задачі або з картки послуги. */
export function useCreateItem() {
  const invalidate = useInvalidate('items')
  return useMutation({
    mutationFn: ({ taskId, serviceId, body }: { taskId?: string; serviceId?: string; body: Schemas['ItemCreateRequest'] }) =>
      taskId
        ? unwrap(api.POST('/api/v1/tasks/{taskId}/items', { params: { path: { taskId } }, body }))
        : unwrap(api.POST('/api/v1/services/{serviceId}/items', { params: { path: { serviceId: serviceId! } }, body })),
    onSuccess: invalidate,
  })
}

export function useUpdateItem() {
  const invalidate = useInvalidate('items')
  return useMutation({
    mutationFn: ({ id, body }: { id: string; body: Schemas['ItemUpdateRequest'] }) =>
      unwrap(api.PUT('/api/v1/items/{id}', { params: { path: { id } }, body })),
    onSuccess: invalidate,
  })
}

/** Завантажити експорт (CSV / XLSX / GeoJSON) за фільтрами. */
export async function downloadItems(format: 'csv' | 'xlsx' | 'geojson', filter: ItemFilter) {
  const query = new URLSearchParams({ format, lang: i18n.language })
  for (const [key, value] of Object.entries(filter)) {
    if (value) query.set(key, value)
  }
  const response = await fetch(`/api/v1/items/export?${query.toString()}`, { credentials: 'include' })
  if (!response.ok) throw new Error(`export ${response.status}`)
  const blob = await response.blob()
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `safetics-items.${format}`
  a.click()
  URL.revokeObjectURL(url)
}

/** Шлях значення довідника: «Магматичні / Граніт». */
export function lookupPaths(lists: LookupList[] | undefined, label: (l: Record<string, string>) => string) {
  const byId = new Map<string, LookupValue>()
  for (const list of lists ?? []) for (const v of list.values) byId.set(v.id, v)
  const paths = new Map<string, string>()
  for (const v of byId.values()) {
    const parts = [label(v.label)]
    let parent = v.parentId ? byId.get(v.parentId) : undefined
    for (let depth = 0; parent && depth < 10; depth++) {
      parts.unshift(label(parent.label))
      parent = parent.parentId ? byId.get(parent.parentId) : undefined
    }
    paths.set(v.id, parts.join(' / '))
  }
  return paths
}
