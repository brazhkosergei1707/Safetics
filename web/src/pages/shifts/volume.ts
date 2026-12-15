import type { TFunction } from 'i18next'

/** Одиниці коду операції (введення в рядку журналу). */
export const CODE_UNITS = ['m', 'm2', 'ha', 'l', 'm3', 'gal', 'pcs'] as const
/** Одиниці типу послуги (звітів); order і h — без розмірності. */
export const SERVICE_UNITS = ['m', 'm2', 'ha', 'l', 'm3', 'gal', 'pcs', 'order', 'h'] as const
export const VOLUME_KINDS = ['none', 'interval', 'quantity', 'items'] as const

const DIMENSION: Record<string, string> = {
  m: 'length',
  m2: 'area',
  ha: 'area',
  l: 'volume',
  m3: 'volume',
  gal: 'volume',
  pcs: 'count',
}

/** Та сама розмірність (довжина, площа, об'єм, штуки). */
export function sameDimension(a?: string | null, b?: string | null) {
  const da = a ? DIMENSION[a] : undefined
  return !!da && da === (b ? DIMENSION[b] : undefined)
}

/**
 * Задача підходить коду з обсягом: послуга без одиниці, з одиницею без розмірності («замовлення», «год»)
 * або тієї ж розмірності.
 */
export function fitsUnit(serviceUnit: string | null | undefined, codeUnit: string | null | undefined) {
  return !serviceUnit || !DIMENSION[serviceUnit] || sameDimension(serviceUnit, codeUnit)
}

export function unitLabel(t: TFunction, unit?: string | null) {
  return unit ? t(`volume.units.${unit}`, { defaultValue: unit }) : ''
}

/** 1.7 → «1,7» за мовою. */
export function amount(value: number | null | undefined, lang: string) {
  return value == null ? '—' : value.toLocaleString(lang, { maximumFractionDigits: 3 })
}
