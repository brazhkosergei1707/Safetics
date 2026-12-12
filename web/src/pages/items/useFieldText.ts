import { useTranslation } from 'react-i18next'
import { type ItemType, lookupPaths, useLookupLists } from '../../api/items'
import { localized } from '../../i18n/localized'

/** Значення поля елемента для показу: довідник — шлях, так / ні, числа з комою. */
export function useFieldText() {
  const { t, i18n } = useTranslation()
  const lists = useLookupLists()
  const paths = lookupPaths(lists.data, (l) => localized(l, i18n.language))
  return (type: ItemType | undefined, key: string, value: unknown) => {
    if (value == null || value === '') return '—'
    const field = type?.fields.find((f) => f.key === key)
    if (field?.type === 'lookup') return paths.get(String(value)) ?? String(value)
    if (typeof value === 'boolean') return value ? t('common.yes') : t('common.no')
    if (typeof value === 'number') return `${value.toLocaleString(i18n.language)}${field?.unit ? ` ${field.unit}` : ''}`
    return String(value)
  }
}
