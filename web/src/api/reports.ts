import { keepPreviousData, useQuery } from '@tanstack/react-query'
import i18n from 'i18next'
import { api, type Schemas, unwrap } from './client'

export type Summary = Schemas['SummaryView']
export type SummaryRow = Schemas['SummaryRow']
export type SummaryPeriod = Summary['period']

export interface SummaryFilter {
  projectId?: string
  assetId?: string
  from: string
  to: string
  period: SummaryPeriod
  depthStep: number
  includeDrafts: boolean
}

/** Зведений звіт: обладнання × період з підсумком. */
export function useSummary(filter: SummaryFilter) {
  return useQuery({
    queryKey: ['reports', 'summary', filter],
    queryFn: () => unwrap(api.GET('/api/v1/reports/summary', { params: { query: filter } })),
    placeholderData: keepPreviousData,
  })
}

export type ServiceTypeReport = Schemas['ServiceTypeReportView']
export type ServiceTypeRow = Schemas['ServiceTypeRow']

export interface ServiceTypeFilter {
  from: string
  to: string
  projectId?: string
  customerId?: string
  byCustomer: boolean
  includeDrafts: boolean
}

/** Звіт «За типами послуг»: рядок — тип (або замовник × тип), обсяг в одиниці типу. */
export function useServiceTypeReport(filter: ServiceTypeFilter) {
  return useQuery({
    queryKey: ['reports', 'service-types', filter],
    queryFn: () => unwrap(api.GET('/api/v1/reports/service-types', { params: { query: filter } })),
    placeholderData: keepPreviousData,
  })
}

/** Завантажити експорт: зведення (без typeId) або один тип послуги; csv / xlsx. */
export async function downloadServiceTypes(filter: ServiceTypeFilter, format: 'csv' | 'xlsx', typeId?: string) {
  const query = new URLSearchParams({ format, lang: i18n.language, from: filter.from, to: filter.to })
  if (filter.projectId) query.set('projectId', filter.projectId)
  if (filter.customerId) query.set('customerId', filter.customerId)
  if (filter.byCustomer && !typeId) query.set('byCustomer', 'true')
  if (filter.includeDrafts) query.set('includeDrafts', 'true')
  const path = typeId ? `/api/v1/reports/service-types/${typeId}/export` : '/api/v1/reports/service-types/export'
  const response = await fetch(`${path}?${query.toString()}`, { credentials: 'include' })
  if (!response.ok) throw new Error(`export ${response.status}`)
  const disposition = response.headers.get('content-disposition') ?? ''
  const name = /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? `safetics-service-types.${format}`
  const url = URL.createObjectURL(await response.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}
