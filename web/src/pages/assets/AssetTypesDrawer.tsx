import { BookOutlined, DeleteOutlined, HolderOutlined, PlusOutlined, SettingOutlined } from '@ant-design/icons'
import { FuelNormInline } from '../warehouse/FuelNormInline'
import { App, Button, Checkbox, Divider, Drawer, Flex, Form, Input, List, Popconfirm, Select, Space, Switch, Tag, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import {
  type AssetType,
  useArchivedAssetTypes,
  useAssetTypes,
  useDeleteAssetType,
  useReorderAssetTypes,
  useRestoreAssetType,
  useSaveAssetType,
} from '../../api/assets'
import { useServiceTypes } from '../../api/services'
import { ServiceTypesDrawer } from '../services/ServiceTypesDrawer'
import { ApiError } from '../../api/client'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { FieldsEditor } from '../../components/FieldsEditor'
import { type FieldFormValues, fieldsFromForm, fieldsToForm } from '../../components/fieldsForm'
import { localized } from '../../i18n/localized'
import { AssetTypeLibraryModal } from './AssetTypeLibraryModal'

const COLORS = ['green', 'blue', 'orange', 'red', 'default']

interface StatusValues {
  code: string
  label: string
  color?: string
  otherLabels?: Record<string, string>
}

interface FormValues {
  code: string
  name: string
  category: 'primary' | 'auxiliary'
  fields: FieldFormValues[]
  statuses: StatusValues[]
  allowedChildTypes: string[]
  checklist: { key?: string; label: string; critical?: boolean; otherLabels?: Record<string, string> }[]
  mainServiceTypeId?: string
  extraServiceTypeIds: string[]
  shiftReport: boolean
}

/**
 * Типи обладнання компанії: поля, статуси, робоча одиниця чи допоміжне, що можна вкладати. Робоча одиниця —
 * типи послуг, які вона виконує (одна основна), і налаштування змін (рапорт, чек-лист). Тут же — типи послуг.
 * Змінювати типи може catalog.manage. Код типу після створення не змінюється.
 */
export function AssetTypesDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const types = useAssetTypes()
  const save = useSaveAssetType()
  const remove = useDeleteAssetType()
  const reorder = useReorderAssetTypes()
  const [libraryOpen, setLibraryOpen] = useState(false)
  const [serviceTypesOpen, setServiceTypesOpen] = useState<'list' | 'new' | null>(null)
  const serviceTypes = useServiceTypes(true)
  const [dragId, setDragId] = useState<string>()
  /** Перемикач «Архів»: лише архівні типи з «Повернути» */
  const [showArchived, setShowArchived] = useState(false)
  const archivedTypes = useArchivedAssetTypes(open && showArchived)
  const restore = useRestoreAssetType()

  const typeList = types.data ?? []
  // Перетягування рядка змінює порядок вкладок на сторінці «Обладнання»
  const dropOn = (targetId: string) => {
    if (!dragId || dragId === targetId) return
    const ids = typeList.map((x) => x.id).filter((id) => id !== dragId)
    ids.splice(ids.indexOf(targetId) + (typeList.findIndex((x) => x.id === dragId) < typeList.findIndex((x) => x.id === targetId) ? 1 : 0), 0, dragId)
    reorder.mutate(ids, { onError: (e) => message.error(errorMessage(e, t)) })
  }
  const onDelete = (type: AssetType) =>
    remove.mutate(type.id, {
      onSuccess: () => message.success(t('assetTypes.deleted')),
      onError: (e) =>
        message.error(
          e instanceof ApiError && e.code === 'type_has_assets'
            ? t('assetTypes.hasAssets', { count: Number(e.fields.assets ?? 0) })
            : errorMessage(e, t),
        ),
    })
  const [form] = Form.useForm<FormValues>()
  const [editing, setEditing] = useState<{ type?: AssetType } | null>(null)
  const lang = i18n.language

  const startEdit = (type?: AssetType) => {
    form.resetFields()
    form.setFieldsValue(
      type
        ? {
            code: type.code,
            name: localized(type.name, lang),
            category: type.category,
            allowedChildTypes: type.allowedChildTypes,
            checklist: (type.checklist ?? []).map((c) => ({
              key: c.key,
              label: localized(c.label, lang),
              critical: c.critical,
              otherLabels: c.label,
            })),
            fields: fieldsToForm(type.fields, lang),
            mainServiceTypeId: type.services.find((x) => x.main)?.serviceTypeId,
            extraServiceTypeIds: type.services.filter((x) => !x.main).map((x) => x.serviceTypeId),
            shiftReport: type.shiftReport,
            statuses: type.statuses.map((s) => ({
              code: s.code,
              label: localized(s.label, lang),
              color: s.color ?? 'default',
              otherLabels: s.label,
            })),
          }
        : {
            category: 'auxiliary',
            fields: [],
            allowedChildTypes: [],
            checklist: [],
            extraServiceTypeIds: [],
            shiftReport: true,
            statuses: [{ code: 'active', label: t('assetTypes.defaultActive'), color: 'green' }],
          },
    )
    setEditing({ type })
  }

  const onFinish = (values: FormValues) => {
    const unit = values.category === 'primary'
    const body = {
      code: values.code,
      name: { ...(editing?.type?.name ?? {}), [lang]: values.name },
      category: values.category,
      allowedChildTypes: values.allowedChildTypes ?? [],
      checklist: checklistFromForm(values.checklist ?? [], lang),
      fields: fieldsFromForm(values.fields, lang),
      statuses: (values.statuses ?? []).map((s) => ({
        code: s.code,
        label: { ...(s.otherLabels ?? {}), [lang]: s.label },
        color: s.color,
      })),
      services: unit
        ? [
            ...(values.mainServiceTypeId ? [{ serviceTypeId: values.mainServiceTypeId, main: true }] : []),
            ...(values.extraServiceTypeIds ?? [])
              .filter((id) => id !== values.mainServiceTypeId)
              .map((id) => ({ serviceTypeId: id, main: false })),
          ]
        : [],
      shiftReport: unit ? values.shiftReport : true,
    }
    save.mutate(
      { id: editing?.type?.id, body },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          setEditing(null)
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  }

  const required = [{ required: true, message: t('validation.required') }]
  const category = Form.useWatch('category', form) as FormValues['category'] | undefined
  const mainService = Form.useWatch('mainServiceTypeId', form) as string | undefined
  const serviceOptions = (serviceTypes.data ?? [])
    .filter((x) => !x.archived || (editing?.type?.services ?? []).some((s) => s.serviceTypeId === x.id))
    .map((x) => ({ value: x.id, label: localized(x.name, lang) }))
  const otherTypes = typeList.filter((type) => type.code !== editing?.type?.code)

  return (
    <Drawer
      open={open}
      onClose={() => {
        setEditing(null)
        onClose()
      }}
      size={720}
      destroyOnHidden
      title={editing ? (editing.type ? localized(editing.type.name, lang) : t('assetTypes.new')) : t('assetTypes.title')}
      footer={
        editing && (
          <Flex justify="flex-end" gap={8}>
            <Button onClick={() => setEditing(null)}>{t('common.cancel')}</Button>
            <Button type="primary" loading={save.isPending} onClick={() => form.submit()}>
              {t('common.save')}
            </Button>
          </Flex>
        )
      }
    >
      {!editing ? (
        <>
          <Flex justify="space-between" align="center" gap={8} wrap style={{ marginBottom: 12 }}>
            <Flex gap={6} align="center">
              <Switch size="small" checked={showArchived} onChange={setShowArchived} data-testid="asset-types-archived" />
              <Typography.Text>{t('taskTypes.showArchived')}</Typography.Text>
            </Flex>
            <Flex gap={8}>
              <Button icon={<SettingOutlined />} onClick={() => setServiceTypesOpen('list')}>
                {t('serviceTypes.title')}
              </Button>
              <Button icon={<BookOutlined />} onClick={() => setLibraryOpen(true)}>
                {t('assetTypes.fromLibrary')}
              </Button>
              <Button icon={<PlusOutlined />} onClick={() => startEdit()}>
                {t('assetTypes.new')}
              </Button>
            </Flex>
          </Flex>
          {showArchived ? (
            <List<AssetType>
              loading={archivedTypes.isPending}
              dataSource={archivedTypes.data ?? []}
              locale={{ emptyText: t('taskTypes.noArchived') }}
              renderItem={(type) => (
                <List.Item
                  actions={[
                    <Button
                      key="restore"
                      type="link"
                      size="small"
                      loading={restore.isPending && restore.variables === type.id}
                      onClick={() => restore.mutate(type.id, { onError: (e) => message.error(errorMessage(e, t)) })}
                    >
                      {t('customers.restore')}
                    </Button>,
                  ]}
                >
                  <List.Item.Meta
                    title={localized(type.name, i18n.language)}
                    description={`${type.code} · ${t(`assets.${type.category}`)}`}
                  />
                </List.Item>
              )}
            />
          ) : (
            <>
          <Typography.Paragraph type="secondary">{t('assetTypes.orderHint')}</Typography.Paragraph>
          <List<AssetType>
            loading={types.isPending || reorder.isPending}
            dataSource={typeList}
            renderItem={(type) => (
              <List.Item
                draggable
                onDragStart={() => setDragId(type.id)}
                onDragEnd={() => setDragId(undefined)}
                onDragOver={(e) => e.preventDefault()}
                onDrop={(e) => {
                  e.preventDefault()
                  dropOn(type.id)
                }}
                style={{ cursor: 'grab', opacity: dragId === type.id ? 0.4 : 1 }}
                actions={[
                  <Button key="edit" type="link" size="small" onClick={() => startEdit(type)}>
                    {t('common.edit')}
                  </Button>,
                  <Popconfirm
                    key="delete"
                    title={t('assetTypes.deleteConfirm')}
                    description={t('assetTypes.deleteHint')}
                    onConfirm={() => onDelete(type)}
                  >
                    <Button type="link" size="small" danger loading={remove.isPending && remove.variables === type.id}>
                      {t('common.delete')}
                    </Button>
                  </Popconfirm>,
                ]}
              >
                <List.Item.Meta
                  avatar={<HolderOutlined style={{ color: 'var(--ant-color-text-tertiary)', marginTop: 6 }} />}
                  title={
                    <Flex gap={8} align="center">
                      {localized(type.name, lang)}
                      <Tag color={type.category === 'primary' ? 'orange' : undefined}>
                        {t(`assets.${type.category}`)}
                      </Tag>
                    </Flex>
                  }
                  description={[
                    type.code,
                    t('assetTypes.fieldsCount', { count: type.fields.length }),
                    ...type.services.map((x) => (x.main ? `★ ${localized(x.name, lang)}` : localized(x.name, lang))),
                  ].join(' · ')}
                />
              </List.Item>
            )}
          />
            </>
          )}
        </>
      ) : (
        <Form<FormValues> form={form} layout="vertical" onFinish={onFinish} requiredMark="optional">
          <Flex gap={12} wrap>
            <Form.Item name="name" label={t('projects.name')} rules={required} style={{ flex: 1, minWidth: 220 }}>
              <Input />
            </Form.Item>
            <Form.Item name="code" label={t('projects.code')} rules={required} extra={t('personnel.codeHint')}>
              <Input disabled={!!editing.type} style={{ width: 180 }} />
            </Form.Item>
          </Flex>
          <Form.Item name="category" label={t('assetTypes.category')} extra={t('assetTypes.categoryHint')}>
            <Select
              options={[
                { value: 'primary', label: t('assets.primary') },
                { value: 'auxiliary', label: t('assets.auxiliary') },
              ]}
            />
          </Form.Item>
          {category === 'primary' && (
            <div data-testid="unit-services">
              <Divider titlePlacement="start">{t('assetTypes.services')}</Divider>
              <Typography.Paragraph type="secondary">{t('assetTypes.servicesHint')}</Typography.Paragraph>
              <Flex gap={12} wrap align="end">
                <Form.Item name="mainServiceTypeId" label={t('assetTypes.mainService')} rules={required} style={{ minWidth: 240, flex: 1 }}>
                  <Select showSearch={{ optionFilterProp: 'label' }} options={serviceOptions} loading={serviceTypes.isPending} />
                </Form.Item>
                <Form.Item label=" ">
                  <Button icon={<PlusOutlined />} onClick={() => setServiceTypesOpen('new')}>
                    {t('serviceTypes.new')}
                  </Button>
                </Form.Item>
              </Flex>
              <Form.Item name="extraServiceTypeIds" label={t('assetTypes.extraServices')}>
                <Select
                  mode="multiple"
                  showSearch={{ optionFilterProp: 'label' }}
                  options={serviceOptions.filter((o) => o.value !== mainService)}
                />
              </Form.Item>
              <Divider titlePlacement="start">{t('assetTypes.shifts')}</Divider>
              <Form.Item name="shiftReport" valuePropName="checked" extra={t('assetTypes.shiftReportHint')}>
                <Checkbox>{t('assetTypes.shiftReport')}</Checkbox>
              </Form.Item>
            </div>
          )}
          {editing.type && <FuelNormInline assetTypeId={editing.type.id} />}
          <Form.Item name="allowedChildTypes" label={t('assetTypes.children')} extra={t('assetTypes.childrenHint')}>
            <Select
              mode="multiple"
              options={otherTypes.map((type) => ({ value: type.code, label: localized(type.name, lang) }))}
            />
          </Form.Item>

          <Divider titlePlacement="start">{t('assetTypes.fields')}</Divider>
          <FieldsEditor form={form} />

          <Divider titlePlacement="start">{t('assetTypes.checklist')}</Divider>
          <Typography.Paragraph type="secondary">{t('assetTypes.checklistHint')}</Typography.Paragraph>
          <Form.List name="checklist">
            {(items, { add, remove, move }) => (
              <>
                {items.map((item, index) => (
                  <Space key={item.key} align="start" style={{ display: 'flex', marginBottom: 4 }}>
                    <Form.Item name={[item.name, 'label']} rules={required} style={{ marginBottom: 8 }}>
                      <Input placeholder={t('assetTypes.checklistItem')} style={{ width: 380 }} />
                    </Form.Item>
                    <Form.Item name={[item.name, 'critical']} valuePropName="checked" style={{ marginBottom: 8 }}>
                      <Checkbox>{t('checklists.critical')}</Checkbox>
                    </Form.Item>
                    <Button size="small" disabled={index === 0} onClick={() => move(index, index - 1)}>
                      ↑
                    </Button>
                    <Button icon={<DeleteOutlined />} onClick={() => remove(item.name)} />
                  </Space>
                ))}
                <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ critical: false })}>
                  {t('assetTypes.addChecklistItem')}
                </Button>
              </>
            )}
          </Form.List>

          <Divider titlePlacement="start">{t('assetTypes.statuses')}</Divider>
          <Form.List name="statuses">
            {(statuses, { add, remove }) => (
              <>
                {statuses.map((status) => (
                  <Space key={status.key} align="start" wrap style={{ display: 'flex', marginBottom: 4 }}>
                    <Form.Item name={[status.name, 'label']} rules={required}>
                      <Input placeholder={t('assetTypes.fieldLabel')} style={{ width: 180 }} />
                    </Form.Item>
                    <Form.Item name={[status.name, 'code']} rules={required}>
                      <Input placeholder={t('assetTypes.fieldKey')} style={{ width: 140 }} />
                    </Form.Item>
                    <Form.Item name={[status.name, 'color']}>
                      <Select
                        style={{ width: 120 }}
                        options={COLORS.map((c) => ({ value: c, label: <Tag color={c === 'default' ? undefined : c}>{c}</Tag> }))}
                      />
                    </Form.Item>
                    <Button icon={<DeleteOutlined />} disabled={statuses.length === 1} onClick={() => remove(status.name)} />
                  </Space>
                ))}
                <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ color: 'default' })}>
                  {t('assetTypes.addStatus')}
                </Button>
                <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
                  {t('assetTypes.statusesHint')}
                </Typography.Paragraph>
              </>
            )}
          </Form.List>
        </Form>
      )}
      <AssetTypeLibraryModal open={libraryOpen} onClose={() => setLibraryOpen(false)} />
      <ServiceTypesDrawer
        open={!!serviceTypesOpen}
        startNew={serviceTypesOpen === 'new'}
        onClose={() => setServiceTypesOpen(null)}
        onSaved={
          serviceTypesOpen === 'new'
            ? (saved) => {
                // Новий тип послуги: основна, якщо ще не обрано, інакше — додаткова
                if (!form.getFieldValue('mainServiceTypeId')) form.setFieldValue('mainServiceTypeId', saved.id)
                else form.setFieldValue('extraServiceTypeIds', [...(form.getFieldValue('extraServiceTypeIds') ?? []), saved.id])
              }
            : undefined
        }
      />
    </Drawer>
  )
}

/** Пункти чек-листа з форми: наявні ключі зберігаються, нові — з назви (латиниця) або item_N. */
function checklistFromForm(
  rows: { key?: string; label: string; critical?: boolean; otherLabels?: Record<string, string> }[],
  lang: string,
): { key: string; label: Record<string, string>; critical: boolean }[] {
  const used = new Set(rows.map((r) => r.key).filter(Boolean) as string[])
  let n = 1
  return rows.map((r) => {
    let key = r.key
    if (!key) {
      const slug = r.label
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, '_')
        .replace(/^_+|_+$/g, '')
        .slice(0, 40)
      key = /^[a-z]/.test(slug) ? slug : ''
      while (!key || used.has(key)) key = `item_${n++}`
      used.add(key)
    }
    return { key, label: { ...(r.otherLabels ?? {}), [lang]: r.label }, critical: !!r.critical }
  })
}
