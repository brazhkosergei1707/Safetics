import type { ReportItem, ReportItemRequest } from '../../api/items'

/** Запис розділу «Елементи» рапорту: новий елемент або зміна статусу наявного. */
export interface ReportItemEntry extends ReportItemRequest {
  key: string
  action: 'create' | 'status'
  number?: string
  statusFrom?: string
  locked?: boolean
}

let seq = 0
export const nextKey = () => `n${++seq}`

/** Записи рапорту з сервера → записи форми. */
export function entriesFromReport(items: ReportItem[] | undefined): ReportItemEntry[] {
  return (items ?? []).map((x) => ({
    key: x.itemId,
    itemId: x.itemId,
    typeId: x.typeId,
    action: x.action,
    number: x.number,
    timeIndex: x.timeIndex ?? undefined,
    serviceId: x.serviceId ?? undefined,
    status: x.status,
    statusFrom: x.statusFrom ?? undefined,
    attributes: x.attributes,
    foundById: x.foundById ?? undefined,
    latitude: x.latitude ?? undefined,
    longitude: x.longitude ?? undefined,
    locked: x.locked,
  }))
}

/** Записи форми → тіло запиту (наявний елемент — лише статус, поля й рядок). */
export function entriesToRequest(entries: ReportItemEntry[]): ReportItemRequest[] {
  const clean = (a?: Record<string, unknown>) =>
    Object.fromEntries(Object.entries(a ?? {}).filter(([, v]) => v !== undefined && v !== null && v !== ''))
  return entries.map((e) =>
    e.action === 'status'
      ? { itemId: e.itemId, timeIndex: e.timeIndex, status: e.status, attributes: clean(e.attributes) }
      : {
          itemId: e.itemId,
          typeId: e.itemId ? undefined : e.typeId,
          timeIndex: e.timeIndex,
          serviceId: e.serviceId,
          status: e.status,
          attributes: clean(e.attributes),
          foundById: e.foundById,
          latitude: e.latitude,
          longitude: e.longitude,
        },
  )
}
