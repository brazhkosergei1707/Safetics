import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import i18n from 'i18next'
import { api, type Schemas, unwrap } from './client'

export type Warehouse = Schemas['WarehouseView']
export type Balance = Schemas['BalanceView']
export type Movement = Schemas['MovementView']

export interface StockFilter {
  warehouseId?: string
  projectId?: string
  itemId?: string
  from?: string
  to?: string
}

export function useWarehouses(includeArchived = false, enabled = true, projectId?: string) {
  return useQuery({
    queryKey: ['stock', 'warehouses', includeArchived, projectId ?? ''],
    queryFn: () => unwrap(api.GET('/api/v1/warehouses', { params: { query: { includeArchived, projectId } } })),
    enabled,
  })
}

export function useBalances(filter: StockFilter) {
  const { warehouseId, projectId, itemId } = filter
  return useQuery({
    queryKey: ['stock', 'balances', { warehouseId, projectId, itemId }],
    queryFn: () => unwrap(api.GET('/api/v1/stock/balances', { params: { query: { warehouseId, projectId, itemId } } })),
    placeholderData: keepPreviousData,
  })
}

export function useMovements(filter: StockFilter) {
  return useQuery({
    queryKey: ['stock', 'movements', filter],
    queryFn: () => unwrap(api.GET('/api/v1/stock/movements', { params: { query: filter } })),
    placeholderData: keepPreviousData,
  })
}

function useInvalidateStock() {
  const client = useQueryClient()
  return () => client.invalidateQueries({ queryKey: ['stock'] })
}

export function useSaveWarehouse() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: ({ id, body }: { id?: string; body: Schemas['WarehouseRequest'] }) =>
      id
        ? unwrap(api.PUT('/api/v1/warehouses/{id}', { params: { path: { id } }, body }))
        : unwrap(api.POST('/api/v1/warehouses', { body })),
    onSuccess: invalidate,
  })
}

export function useArchiveWarehouse() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: ({ id, restore }: { id: string; restore: boolean }) =>
      restore
        ? unwrap(api.POST('/api/v1/warehouses/{id}/restore', { params: { path: { id } } }))
        : unwrap(api.POST('/api/v1/warehouses/{id}/archive', { params: { path: { id } } })),
    onSuccess: invalidate,
  })
}

export function useReceive() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (body: Schemas['ReceiptRequest']) => unwrap(api.POST('/api/v1/stock/receipts', { body })),
    onSuccess: invalidate,
  })
}

export function useInventory() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (body: Schemas['InventoryRequest']) => unwrap(api.POST('/api/v1/stock/inventory', { body })),
    onSuccess: invalidate,
  })
}

/** Рухи в CSV / XLSX з тими самими фільтрами. */
export async function downloadMovements(filter: StockFilter, format: 'csv' | 'xlsx') {
  const query = new URLSearchParams({ format, lang: i18n.language })
  for (const [key, value] of Object.entries(filter)) if (value) query.set(key, value)
  const response = await fetch(`/api/v1/stock/movements/export?${query.toString()}`, { credentials: 'include' })
  if (!response.ok) throw new Error(`export ${response.status}`)
  const disposition = response.headers.get('content-disposition') ?? ''
  const name = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? `safetics-stock-movements.${format}`
  const url = URL.createObjectURL(await response.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}

export type Transfer = Schemas['TransferView']
export type SupplyRequest = Schemas['SupplyRequestView']

/** projectId — лише переміщення / заявки складів проєкту (вкладка «Склад» проєкту). */
export function useTransfers(status?: string, projectId?: string) {
  return useQuery({
    queryKey: ['stock', 'transfers', status ?? '', projectId ?? ''],
    queryFn: () => unwrap(api.GET('/api/v1/stock/transfers', { params: { query: { status, projectId } } })),
  })
}

export function useSupplyRequests(status?: string, projectId?: string) {
  return useQuery({
    queryKey: ['stock', 'requests', status ?? '', projectId ?? ''],
    queryFn: () => unwrap(api.GET('/api/v1/stock/requests', { params: { query: { status, projectId } } })),
  })
}

export function useSendTransfer() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (body: Schemas['TransferRequest']) => unwrap(api.POST('/api/v1/stock/transfers', { body })),
    onSuccess: invalidate,
  })
}

export function useReceiveTransfer() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ id, body }: { id: string; body: Schemas['ReceiveRequest'] }) =>
      unwrap(api.POST('/api/v1/stock/transfers/{id}/receive', { params: { path: { id } }, body })),
    // Розбіжність створює задачу менеджеру
    onSuccess: () => Promise.all([client.invalidateQueries({ queryKey: ['stock'] }), client.invalidateQueries({ queryKey: ['tasks'] })]),
  })
}

export function useCancelTransfer() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (id: string) => unwrap(api.POST('/api/v1/stock/transfers/{id}/cancel', { params: { path: { id } } })),
    onSuccess: invalidate,
  })
}

export function useCreateSupplyRequest() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (body: Schemas['SupplyRequestCreate']) => unwrap(api.POST('/api/v1/stock/requests', { body })),
    onSuccess: invalidate,
  })
}

/** Відповідальні за заявку на склад (з «Склад: надходження»); preferred — за замовчуванням. */
export function useRequestAssignees(warehouseId: string | undefined, enabled = true) {
  return useQuery({
    queryKey: ['stock', 'request-assignees', warehouseId ?? null],
    queryFn: () => unwrap(api.GET('/api/v1/stock/requests/assignees', { params: { query: { warehouseId } } })),
    enabled,
    placeholderData: keepPreviousData,
  })
}

export function useSupplyRequestAction() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: ({ id, action }: { id: string; action: 'start' | 'cancel' }) =>
      action === 'start'
        ? unwrap(api.POST('/api/v1/stock/requests/{id}/start', { params: { path: { id } } }))
        : unwrap(api.POST('/api/v1/stock/requests/{id}/cancel', { params: { path: { id } } })),
    onSuccess: invalidate,
  })
}

export type ForecastRow = Schemas['ForecastRow']

export function useForecast(filter: { warehouseId?: string; projectId?: string; days?: number }) {
  return useQuery({
    queryKey: ['stock', 'forecast', filter],
    queryFn: () => unwrap(api.GET('/api/v1/stock/forecast', { params: { query: filter } })),
    placeholderData: keepPreviousData,
  })
}

export function useSavePolicy() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (body: Schemas['StockPolicyRequest']) => unwrap(api.PUT('/api/v1/stock/policies', { body })),
    onSuccess: invalidate,
  })
}

/** Портал замовника: залишки й рух його давальницьких матеріалів. */
export function usePortalBalances() {
  return useQuery({
    queryKey: ['stock', 'portal', 'balances'],
    queryFn: () => unwrap(api.GET('/api/v1/portal/stock/balances')),
  })
}

export function usePortalMovements(from?: string, to?: string) {
  return useQuery({
    queryKey: ['stock', 'portal', 'movements', from, to],
    queryFn: () => unwrap(api.GET('/api/v1/portal/stock/movements', { params: { query: { from, to } } })),
    placeholderData: keepPreviousData,
  })
}

// ---------------------------------------------------------------- паливо

export type FuelNorm = Schemas['FuelNormView']
export type FuelRow = Schemas['FuelRow']
export interface FuelFilter {
  from?: string
  to?: string
  projectId?: string
  assetId?: string
}

export function useFuelNorms(enabled = true) {
  return useQuery({
    queryKey: ['stock', 'fuel-norms'],
    queryFn: () => unwrap(api.GET('/api/v1/fuel/norms')),
    enabled,
  })
}

export function useFuelReport(filter: FuelFilter) {
  return useQuery({
    queryKey: ['stock', 'fuel', filter],
    queryFn: () => unwrap(api.GET('/api/v1/fuel/report', { params: { query: filter } })),
    placeholderData: keepPreviousData,
  })
}

export function useSaveFuelNorm() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (body: Schemas['FuelNormRequest']) => unwrap(api.PUT('/api/v1/fuel/norms', { body })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['stock'] }),
  })
}

export function useDeleteFuelNorm() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (id: string) => unwrap(api.DELETE('/api/v1/fuel/norms/{id}', { params: { path: { id } } })),
    onSuccess: () => client.invalidateQueries({ queryKey: ['stock'] }),
  })
}

/** Звіт «норма / факт» у CSV / XLSX з тими самими фільтрами. */
export async function downloadFuel(filter: FuelFilter, format: 'csv' | 'xlsx') {
  const query = new URLSearchParams({ format, lang: i18n.language })
  for (const [key, value] of Object.entries(filter)) if (value) query.set(key, value)
  const response = await fetch(`/api/v1/fuel/report/export?${query.toString()}`, { credentials: 'include' })
  if (!response.ok) throw new Error(`export ${response.status}`)
  const disposition = response.headers.get('content-disposition') ?? ''
  const name = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? `safetics-fuel.${format}`
  const url = URL.createObjectURL(await response.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}

// ---------------------------------------------------------------- серійні одиниці

export type SerialUnit = Schemas['SerialUnitView']
export type SerialEvent = Schemas['SerialEventView']
export interface SerialFilter {
  projectId?: string
  status?: string
  itemId?: string
  warehouseId?: string
  assetId?: string
  q?: string
}

export function useSerials(filter: SerialFilter, enabled = true) {
  return useQuery({
    queryKey: ['stock', 'serials', filter],
    queryFn: () => unwrap(api.GET('/api/v1/stock/serials', { params: { query: { ...filter, q: filter.q || undefined } } })),
    placeholderData: keepPreviousData,
    enabled,
  })
}

export function useSerialHistory(id: string | undefined) {
  return useQuery({
    queryKey: ['stock', 'serial-history', id],
    queryFn: () => unwrap(api.GET('/api/v1/stock/serials/{id}/history', { params: { path: { id: id! } } })),
    enabled: !!id,
  })
}

export type SerialAction =
  | { kind: 'install'; id: string; body: Schemas['SerialInstallRequest'] }
  | { kind: 'remove'; id: string; body: Schemas['SerialRemoveRequest'] }
  | { kind: 'writeOff'; id: string; body: Schemas['SerialWriteOffRequest'] }

export function useSerialAction() {
  const invalidate = useInvalidateStock()
  return useMutation({
    mutationFn: (action: SerialAction) => {
      const path = { params: { path: { id: action.id } } }
      switch (action.kind) {
        case 'install':
          return unwrap(api.POST('/api/v1/stock/serials/{id}/install', { ...path, body: action.body }))
        case 'remove':
          return unwrap(api.POST('/api/v1/stock/serials/{id}/remove', { ...path, body: action.body }))
        default:
          return unwrap(api.POST('/api/v1/stock/serials/{id}/write-off', { ...path, body: action.body }))
      }
    },
    onSuccess: invalidate,
  })
}

/** Вільні номери «КОД-0001» (нічого не записує). */
export function generateSerials(itemId: string, count: number) {
  return unwrap(api.POST('/api/v1/stock/serials/generate', { body: { itemId, count } }))
}

export type SerialResource = Schemas['SerialResourceRow']
export interface ResourceFilter {
  itemId?: string
  from?: string
  to?: string
}

export function useSerialResource(id: string | undefined) {
  return useQuery({
    queryKey: ['stock', 'serial-resource', id],
    queryFn: () => unwrap(api.GET('/api/v1/stock/serials/{id}/resource', { params: { path: { id: id! } } })),
    enabled: !!id,
  })
}

export function useResourceReport(filter: ResourceFilter) {
  return useQuery({
    queryKey: ['stock', 'serial-resource-report', filter],
    queryFn: () => unwrap(api.GET('/api/v1/stock/serials/resource', { params: { query: filter } })),
    placeholderData: keepPreviousData,
  })
}

/** Звіт «Ресурс» у CSV / XLSX. */
export async function downloadResource(filter: ResourceFilter, format: 'csv' | 'xlsx') {
  const query = new URLSearchParams({ format, lang: i18n.language })
  for (const [key, value] of Object.entries(filter)) if (value) query.set(key, value)
  const response = await fetch(`/api/v1/stock/serials/resource/export?${query.toString()}`, { credentials: 'include' })
  if (!response.ok) throw new Error(`export ${response.status}`)
  const disposition = response.headers.get('content-disposition') ?? ''
  const name = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? `safetics-serial-resource.${format}`
  const url = URL.createObjectURL(await response.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}
