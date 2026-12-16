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

export function useWarehouses(includeArchived = false, enabled = true) {
  return useQuery({
    queryKey: ['stock', 'warehouses', includeArchived],
    queryFn: () => unwrap(api.GET('/api/v1/warehouses', { params: { query: { includeArchived } } })),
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
