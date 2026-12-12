import { Alert, Flex, Form, InputNumber, Modal, Select, Tag } from 'antd'
import { useEffect } from 'react'
import { useTranslation } from 'react-i18next'
import { type ItemType, useItems } from '../../api/items'
import { AttributeField } from '../../components/AttributeField'
import { localized } from '../../i18n/localized'

/** Значення форми елемента (новий, створений у цьому рапорті або наявний). */
export interface ItemFormValues {
  itemId?: string
  typeId?: string
  status?: string
  attributes: Record<string, unknown>
  foundById?: string
  serviceId?: string
  latitude?: number
  longitude?: number
  timeIndex?: number
}

interface Props {
  open: boolean
  title: string
  types: ItemType[]
  value?: ItemFormValues
  /** Тип не змінюється (наявний елемент) */
  typeLocked?: boolean
  /** Дані створення (хто знайшов, координати) не змінюються */
  creationLocked?: boolean
  /** Хто знайшов — варіанти (бригада зміни); порожньо — поле не показується */
  people?: { value: string; label: string }[]
  /** Рядки журналу рапорту; порожньо — поле не показується */
  rows?: { value: number; label: string }[]
  /** Послуги проєкту; порожньо — поле не показується (послуга з рядка або з задачі / картки) */
  services?: { value: string; label: string }[]
  /** Обрати наявний елемент проєкту (зміна статусу з рапорту) */
  pickFromProject?: string
  loading?: boolean
  onSubmit: (values: ItemFormValues) => void
  onCancel: () => void
}

/** Форма елемента: тип, статус, поля типу (зокрема довідник), хто знайшов, координати, рядок журналу. */
export function ItemFormModal(props: Props) {
  const {
    open, title, types, value, typeLocked, creationLocked, people, rows, services, pickFromProject, loading, onSubmit, onCancel,
  } = props
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const [form] = Form.useForm<ItemFormValues>()
  const typeId = Form.useWatch('typeId', form) as string | undefined
  const itemId = Form.useWatch('itemId', form) as string | undefined
  const projectItems = useItems({ projectId: pickFromProject }, { limit: 500, offset: 0 }, open && !!pickFromProject)
  const type = types.find((x) => x.id === typeId)
  const required = [{ required: true, message: t('validation.required') }]

  useEffect(() => {
    if (!open) return
    form.resetFields()
    form.setFieldsValue(value ?? { attributes: {} })
  }, [open, value, form])

  // Наявний елемент обрано — тип, статус і поля з нього
  const onPick = (id: string) => {
    const item = projectItems.data?.items.find((x) => x.id === id)
    if (!item) return
    form.setFieldsValue({ typeId: item.typeId, status: item.status, attributes: item.attributes })
  }

  return (
    <Modal
      open={open}
      title={title}
      okText={t('common.save')}
      okButtonProps={{ loading }}
      onOk={() => form.submit()}
      onCancel={onCancel}
      destroyOnHidden
      width={640}
    >
      <Form<ItemFormValues> form={form} layout="vertical" requiredMark="optional" onFinish={(v) => onSubmit({ ...value, ...v })}>
        {pickFromProject && !value?.itemId && (
          <Form.Item name="itemId" label={t('items.pickExisting')} rules={required}>
            <Select
              showSearch={{ optionFilterProp: 'label' }}
              loading={projectItems.isPending}
              onChange={onPick}
              options={(projectItems.data?.items ?? []).map((x) => ({
                value: x.id,
                label: `${x.number} · ${localized(x.typeName, lang)}${x.serviceCode ? ` · ${x.serviceCode}` : ''}`,
              }))}
            />
          </Form.Item>
        )}
        {(!pickFromProject || itemId || value?.itemId) && (
          <>
            {creationLocked && <Alert type="info" showIcon style={{ marginBottom: 12 }} title={t('items.lockedHint')} />}
            <Flex gap={12} wrap>
              <Form.Item name="typeId" label={t('items.type')} rules={required} style={{ minWidth: 240, flex: 1 }}>
                <Select
                  disabled={typeLocked || !!pickFromProject}
                  options={types.filter((x) => !x.archived || x.id === typeId).map((x) => ({ value: x.id, label: localized(x.name, lang) }))}
                  onChange={() => form.setFieldValue('status', undefined)}
                />
              </Form.Item>
              <Form.Item name="status" label={t('items.status')} style={{ minWidth: 200 }}>
                <Select
                  allowClear
                  placeholder={type ? localized(type.statuses[0]?.label, lang) : undefined}
                  options={(type?.statuses ?? []).map((s) => ({
                    value: s.code,
                    label: <Tag color={s.color && s.color !== 'default' ? s.color : undefined}>{localized(s.label, lang)}</Tag>,
                  }))}
                />
              </Form.Item>
            </Flex>
            {rows && rows.length > 0 && (
              <Form.Item name="timeIndex" label={t('items.timeRow')}>
                <Select allowClear placeholder={t('items.noRow')} options={rows} />
              </Form.Item>
            )}
            {services && services.length > 0 && !pickFromProject && (
              <Form.Item name="serviceId" label={t('items.service')} extra={t('items.serviceHint')}>
                <Select allowClear disabled={creationLocked} options={services} />
              </Form.Item>
            )}
            {people && !pickFromProject && (
              <Form.Item name="foundById" label={t('items.foundBy')}>
                <Select allowClear disabled={creationLocked} options={people} />
              </Form.Item>
            )}
            {!pickFromProject && (
              <Flex gap={12}>
                <Form.Item
                  name="latitude"
                  label={t('items.latitude')}
                  rules={type?.requiresCoordinates ? required : undefined}
                >
                  <InputNumber min={-90} max={90} step={0.000001} disabled={creationLocked} style={{ width: 180 }} />
                </Form.Item>
                <Form.Item
                  name="longitude"
                  label={t('items.longitude')}
                  rules={type?.requiresCoordinates ? required : undefined}
                >
                  <InputNumber min={-180} max={180} step={0.000001} disabled={creationLocked} style={{ width: 180 }} />
                </Form.Item>
              </Flex>
            )}
            {(type?.fields ?? []).map((field) => (
              <AttributeField key={field.key} field={field} language={lang} />
            ))}
          </>
        )}
      </Form>
    </Modal>
  )
}
