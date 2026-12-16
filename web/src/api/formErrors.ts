import type { FormInstance } from 'antd'
import type { TFunction } from 'i18next'
import { ApiError } from './client'

/**
 * Показує помилки полів із сервера біля полів форми. Ключі сервера переводяться в шлях форми:
 * "shifts[1].start" → ['shifts', 1, 'start'], "attributes.dip" → ['attributes', 'dip'].
 * Повертає false, якщо в помилці немає полів (тоді показати загальне повідомлення).
 */
export function applyFieldErrors(
  form: FormInstance,
  error: unknown,
  t: TFunction,
  /** Перейменування полів сервера на поля форми: {password: 'adminPassword'} */
  rename: Record<string, string> = {},
): boolean {
  if (!(error instanceof ApiError)) return false
  const entries = Object.entries(error.fields).map(([key, code]) => [rename[key] ?? key, code] as const)
  if (entries.length === 0) return false
  const names = entries.map(([key]) =>
    key.split('.').flatMap((part) => {
      const match = /^(.+)\[(\d+)]$/.exec(part)
      return match ? [match[1], Number(match[2])] : [part]
    }),
  )
  form.setFields(
    entries.map(([, code], i) => ({
      name: names[i],
      errors: [t(`validation.${code}`, { defaultValue: code })],
    })),
  )
  // Помилка лише на полях, яких немає на екрані, — без загального повідомлення форма «мовчить»
  const shown = form.getFieldsError(names).some((f) => f.errors.length > 0)
  return shown
}

/**
 * Текст для помилки без полів на екрані: відомий код → переклад, інакше — «сервер недоступний».
 * Помилки полів, яких немає у формі, перелічуються: «Не збережено: …: Замовник — Обов'язкове поле».
 */
export function errorMessage(error: unknown, t: TFunction): string {
  if (error instanceof ApiError && error.code) {
    const text = t(`apiErrors.${error.code}`, { defaultValue: t('errors.serverUnavailable') })
    // Повідомлення з {{полями}} (shift_exists_elsewhere: {{project}}) підставляє їх саме, без переліку полів
    const filled = t(`apiErrors.${error.code}`, { ...error.fields, defaultValue: text })
    if (filled !== text) return filled
    const fields = Object.entries(error.fields)
    if (fields.length === 0) return text
    const details = fields
      .map(([key, code]) => `${t(`fieldNames.${key}`, { defaultValue: key })} — ${t(`validation.${code}`, { defaultValue: code })}`)
      .join('; ')
    return `${text}: ${details}`
  }
  return t('errors.serverUnavailable')
}

/** Помилки про відповідального (crew: one_lead / lead_required, crew[i].lead: no_login) — біля поля «Відповідальний». */
export function leadRename(error: unknown): Record<string, string> {
  if (!(error instanceof ApiError)) return {}
  const rename: Record<string, string> = { crew: 'leadId' }
  for (const key of Object.keys(error.fields)) {
    if (key.endsWith('.lead')) rename[key] = 'leadId'
  }
  return rename
}
