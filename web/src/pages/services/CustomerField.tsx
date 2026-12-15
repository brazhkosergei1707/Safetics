import { Form, Input, Select } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import type { Project } from '../../api/projects'
import { useCustomerOptions } from '../../api/services'
import { NEW_CUSTOMER } from './customerPayload'


/**
 * Поле «Замовник» (форма, name="customerId"): у проєкті із замовником — його замовник (лише перегляд);
 * у постійному проєкті — обов'язковий вибір з пошуком і «+ Новий замовник» (дозвіл «Створення замовників»).
 */
export function CustomerField({
  project,
  current,
  editable,
  enabled,
  testId,
}: {
  project: Project
  /** Поточний замовник запису — навіть якщо його немає у списку (немає прав на перегляд замовників) */
  current?: { id?: string | null; name?: string | null }
  editable: boolean
  enabled: boolean
  testId?: string
}) {
  const { t } = useTranslation()
  const { data: session } = useSession()
  const own = !project.customerId
  const canCreate = hasPermission(session, 'client.create')
  const customers = useCustomerOptions(project.id, enabled && own && editable)
  const [search, setSearch] = useState('')
  const typed = search.trim()
  const exists = (customers.data ?? []).some((c) => c.name.toLowerCase() === typed.toLowerCase())
  const options = [
    ...(current?.id && !(customers.data ?? []).some((c) => c.id === current.id)
      ? [{ value: current.id, label: current.name ?? '' }]
      : []),
    ...(customers.data ?? []).map((c) => ({ value: c.id, label: c.name })),
    ...(canCreate && typed && !exists ? [{ value: `${NEW_CUSTOMER}${typed}`, label: t('services.newCustomer', { name: typed }) }] : []),
  ]
  if (!own) {
    return (
      <Form.Item label={t('projects.customer')}>
        <Input value={project.customerName ?? ''} disabled />
      </Form.Item>
    )
  }
  return (
    <Form.Item
      name="customerId"
      label={t('projects.customer')}
      rules={[{ required: true, message: t('validation.required') }]}
      extra={canCreate && editable ? t('services.customerHint') : undefined}
    >
      {editable ? (
        <Select
          allowClear
          data-testid={testId}
          showSearch={{ optionFilterProp: 'label', onSearch: setSearch }}
          loading={customers.isPending}
          options={options}
          onChange={() => setSearch('')}
        />
      ) : (
        <Input value={current?.name ?? ''} disabled />
      )}
    </Form.Item>
  )
}
