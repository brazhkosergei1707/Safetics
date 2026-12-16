import i18n from 'i18next'
import { ApiError } from './client'

/** Завантажити файл з API (шаблон, експорт): ім'я — із Content-Disposition. */
export async function downloadFile(path: string, params: Record<string, string | undefined>, fallbackName: string) {
  const query = new URLSearchParams({ lang: i18n.language })
  for (const [key, value] of Object.entries(params)) if (value) query.set(key, value)
  const response = await fetch(`${path}?${query.toString()}`, { credentials: 'include' })
  if (!response.ok) throw new ApiError(response.status)
  const disposition = response.headers.get('content-disposition') ?? ''
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)?.[1]
  const name = encoded ? decodeURIComponent(encoded) : (/filename="?([^";]+)"?/.exec(disposition)?.[1] ?? fallbackName)
  const url = URL.createObjectURL(await response.blob())
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}

/** Надіслати файл (multipart, поле file) і отримати JSON; помилка API — ApiError з кодом і полями. */
export async function uploadFile<T>(path: string, file: File, params: Record<string, string | undefined> = {}): Promise<T> {
  const query = new URLSearchParams({ lang: i18n.language })
  for (const [key, value] of Object.entries(params)) if (value) query.set(key, value)
  const body = new FormData()
  body.append('file', file)
  const send = () => fetch(`${path}?${query.toString()}`, { method: 'POST', credentials: 'include', body })
  let response = await send()
  if (response.status === 401) {
    const refreshed = await fetch('/api/v1/auth/refresh', { method: 'POST', credentials: 'include' })
    if (refreshed.ok) response = await send()
  }
  if (!response.ok) {
    const error = (await response.json().catch(() => ({}))) as { error?: string; fields?: Record<string, string> }
    throw new ApiError(response.status, error.error, error.fields ?? {})
  }
  return (await response.json()) as T
}
