import type { Dayjs } from 'dayjs'
import type { Schemas } from '../../api/client'

type ShiftReport = Schemas['ShiftReportView']

export interface IntervalFields {
  depthFrom?: number
  depthTo?: number
  coreSize?: string
  coreLength?: number
  comment?: string
  /** Інші поля рядка інтервального коду (крім типорозміру й керна) */
  fields?: Record<string, unknown>
}

/** Обсяг рядка з кодом виду «кількість»: в одиниці коду, поля рядка за кодом. */
export interface VolumeFields {
  quantity?: number
  fields?: Record<string, unknown>
  comment?: string
}

const INTERVAL_KEYS = new Set(['coreSize', 'coreLength'])

/** Рядок журналу часу; interval — лише для інтервального коду («Буріння»), volume — для коду «кількість». */
export interface TimeRow {
  from?: Dayjs
  to?: Dayjs
  activityCodeId?: string
  taskId?: string
  comment?: string
  interval?: IntervalFields
  volume?: VolumeFields
  /** Витрати під рядком: позиції, прив'язані до коду рядка (бентоніт під бурінням) */
  consumables?: RowConsumable[]
}

export interface RowConsumable {
  itemId?: string
  quantity?: number
  comment?: string
}

/** Рядки рапорту → рядки форми (час — у годинник зміни). */
export function timeRowsFromReport(times: ShiftReport['times'], toClock: (offset: number) => Dayjs): TimeRow[] {
  return times.map((x) => ({
    from: toClock(x.startMinute),
    to: toClock(x.endMinute),
    activityCodeId: x.activityCodeId,
    taskId: x.taskId ?? undefined,
    comment: x.comment ?? undefined,
    interval: x.interval
      ? {
          depthFrom: x.interval.depthFrom,
          depthTo: x.interval.depthTo,
          coreSize: x.interval.coreSize ?? undefined,
          coreLength: x.interval.coreLength ?? undefined,
          comment: x.interval.comment ?? undefined,
          fields: Object.fromEntries(Object.entries(x.volume?.fields ?? {}).filter(([key]) => !INTERVAL_KEYS.has(key))),
        }
      : undefined,
    volume:
      x.volumeKind === 'quantity' && x.volume
        ? { quantity: x.volume.quantity, fields: { ...x.volume.fields }, comment: x.volume.comment ?? undefined }
        : undefined,
  }))
}

/** Порожні значення полів рядка не надсилаються. */
function cleanFields(fields: Record<string, unknown> | undefined) {
  const result = Object.fromEntries(
    Object.entries(fields ?? {}).filter(([, value]) => value != null && !(typeof value === 'string' && value.trim() === '')),
  )
  return Object.keys(result).length > 0 ? result : undefined
}

/**
 * Рядки форми → запит. Інтервал надсилається лише для інтервального коду з глибинами, обсяг — лише для
 * коду «кількість» зі значенням.
 */
export function timeRowsToRequest(
  rows: TimeRow[] | undefined,
  drillingCodes: Set<string>,
  toOffset: (value: Dayjs, isEnd: boolean) => number,
  quantityCodes: Set<string> = new Set(),
): Schemas['TimeEntryRequest'][] {
  return (rows ?? [])
    .filter((x) => x.from && x.to && x.activityCodeId)
    .map((x) => {
      const i = x.interval
      const withInterval = drillingCodes.has(x.activityCodeId!) && i?.depthFrom != null && i?.depthTo != null
      const v = x.volume
      const withVolume = quantityCodes.has(x.activityCodeId!) && v?.quantity != null
      return {
        startMinute: toOffset(x.from!, false),
        endMinute: toOffset(x.to!, true),
        activityCodeId: x.activityCodeId!,
        taskId: x.taskId,
        comment: x.comment,
        interval: withInterval
          ? {
              depthFrom: i.depthFrom!,
              depthTo: i.depthTo!,
              coreSize: i.coreSize,
              coreLength: i.coreLength,
              comment: i.comment,
              fields: cleanFields(i.fields),
            }
          : undefined,
        volume: withVolume ? { quantity: v.quantity!, fields: cleanFields(v.fields), comment: v.comment } : undefined,
      }
    })
}

/** Інтервал у таблиці «лише для читання»: 35,5 → 41,5 м · HQ · керн 5,8 м · 96,7 %. */
export function intervalText(interval: Schemas['IntervalView'] | undefined, t: (key: string) => string) {
  if (!interval) return ''
  const parts = [`${interval.depthFrom} → ${interval.depthTo} m (${interval.meters} m)`]
  if (interval.coreSize) parts.push(interval.coreSize)
  if (interval.coreLength != null) parts.push(`${t('reports.core')} ${interval.coreLength} m`)
  if (interval.recovery != null) parts.push(`${interval.recovery}%`)
  return parts.join(' · ')
}
