import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { App, Button, Checkbox, Divider, Drawer, Flex, Form, Input, List, Select, Space, Tabs, Tag, Tree, type TreeDataNode, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import {
  type ItemType,
  type LookupList,
  type LookupValue,
  useArchiveItemType,
  useItemTypes,
  useLookupLists,
  useSaveItemType,
  useSaveLookupList,
  useSaveLookupValue,
} from '../../api/items'
import { FieldsEditor } from '../../components/FieldsEditor'
import { type FieldFormValues, fieldsFromForm, fieldsToForm } from '../../components/fieldsForm'
import { localized } from '../../i18n/localized'

const COLORS = ['default', 'blue', 'orange', 'green', 'red']

interface StatusValues {
  code: string
  label: string
  color?: string
  otherLabels?: Record<string, string>
}

interface FormValues {
  code: string
  name: string
  numberPrefix: string
  fields: FieldFormValues[]
  statuses: StatusValues[]
  requiresCoordinates?: boolean
  requiresPhoto?: boolean
  clientVisible?: boolean
}

/** Типи елементів (поля, статуси, префікс, прапорці) і довідники компанії. catalog.manage. */
export function ItemTypesDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const types = useItemTypes(true, open)
  const save = useSaveItemType()
  const archive = useArchiveItemType()
  const [tab, setTab] = useState<'types' | 'lookups'>('types')
  const [editing, setEditing] = useState<{ type?: ItemType } | null>(null)
  const [form] = Form.useForm<FormValues>()
  const required = [{ required: true, message: t('validation.required') }]

  const startEdit = (type?: ItemType) => {
    form.resetFields()
    form.setFieldsValue(
      type
        ? {
            code: type.code,
            name: localized(type.name, lang),
            numberPrefix: type.numberPrefix,
            fields: fieldsToForm(type.fields, lang),
            statuses: type.statuses.map((s) => ({
              code: s.code,
              label: localized(s.label, lang),
              color: s.color ?? 'default',
              otherLabels: s.label,
            })),
            requiresCoordinates: type.requiresCoordinates,
            requiresPhoto: type.requiresPhoto,
            clientVisible: type.clientVisible,
          }
        : { fields: [], statuses: [{ code: 'found', label: '', color: 'blue' }] },
    )
    setEditing({ type })
  }

  const onFinish = (values: FormValues) =>
    save.mutate(
      {
        id: editing?.type?.id,
        body: {
          code: values.code,
          name: { ...(editing?.type?.name ?? {}), [lang]: values.name },
          numberPrefix: values.numberPrefix,
          fields: fieldsFromForm(values.fields, lang),
          statuses: (values.statuses ?? []).map((s) => ({
            code: s.code,
            label: { ...(s.otherLabels ?? {}), [lang]: s.label },
            color: s.color,
          })),
          requiresCoordinates: values.requiresCoordinates ?? false,
          requiresPhoto: values.requiresPhoto ?? false,
          clientVisible: values.clientVisible ?? false,
        },
      },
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

  const typesList = (
    <>
      <Flex justify="flex-end" style={{ marginBottom: 12 }}>
        <Button icon={<PlusOutlined />} onClick={() => startEdit()}>
          {t('items.newType')}
        </Button>
      </Flex>
      <List<ItemType>
        loading={types.isPending}
        dataSource={types.data ?? []}
        renderItem={(type) => (
          <List.Item
            actions={[
              <Button key="edit" type="link" size="small" onClick={() => startEdit(type)}>
                {t('common.edit')}
              </Button>,
              <Button key="archive" type="link" size="small" onClick={() => archive.mutate({ id: type.id, restore: type.archived })}>
                {type.archived ? t('customers.restore') : t('assets.archive')}
              </Button>,
            ]}
          >
            <List.Item.Meta
              title={
                <Flex gap={8} align="center" wrap>
                  {localized(type.name, lang)}
                  <Tag>{type.numberPrefix}-001</Tag>
                  {type.clientVisible && <Tag color="blue">{t('items.clientVisible')}</Tag>}
                  {type.requiresCoordinates && <Tag>{t('items.requiresCoordinates')}</Tag>}
                  {type.archived && <Tag>{t('validation.archived')}</Tag>}
                </Flex>
              }
              description={`${type.code} · ${type.statuses.map((s) => localized(s.label, lang)).join(' → ')}`}
            />
          </List.Item>
        )}
      />
    </>
  )

  const typeEditor = editing && (
    <Form<FormValues> form={form} layout="vertical" onFinish={onFinish} requiredMark="optional">
      <Flex gap={12} wrap>
        <Form.Item name="name" label={t('items.name')} rules={required} style={{ flex: 1, minWidth: 220 }}>
          <Input />
        </Form.Item>
        <Form.Item name="code" label={t('items.code')} rules={required} extra={t('personnel.codeHint')}>
          <Input disabled={!!editing.type} style={{ width: 180 }} />
        </Form.Item>
        <Form.Item name="numberPrefix" label={t('items.prefix')} rules={required} extra={t('items.prefixHint')}>
          <Input maxLength={5} style={{ width: 120 }} />
        </Form.Item>
      </Flex>
      <Flex gap={16} wrap>
        <Form.Item name="requiresCoordinates" valuePropName="checked">
          <Checkbox>{t('items.requiresCoordinates')}</Checkbox>
        </Form.Item>
        <Form.Item name="requiresPhoto" valuePropName="checked" extra={t('items.requiresPhotoHint')}>
          <Checkbox>{t('items.requiresPhoto')}</Checkbox>
        </Form.Item>
        <Form.Item name="clientVisible" valuePropName="checked">
          <Checkbox>{t('items.clientVisible')}</Checkbox>
        </Form.Item>
      </Flex>
      <Divider titlePlacement="start">{t('items.statuses')}</Divider>
      <Form.List name="statuses">
        {(statuses, { add, remove }) => (
          <>
            {statuses.map((status) => (
              <Space key={status.key} align="start" wrap style={{ display: 'flex', marginBottom: 4 }}>
                <Form.Item name={[status.name, 'label']} rules={required}>
                  <Input placeholder={t('items.statusLabel')} style={{ width: 200 }} />
                </Form.Item>
                <Form.Item name={[status.name, 'code']} rules={required}>
                  <Input placeholder={t('items.statusCode')} style={{ width: 150 }} />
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
              {t('items.addStatus')}
            </Button>
            <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
              {t('items.statusesHint')}
            </Typography.Paragraph>
          </>
        )}
      </Form.List>
      <Divider titlePlacement="start">{t('items.fields')}</Divider>
      <FieldsEditor form={form} allowLookup />
    </Form>
  )

  return (
    <Drawer
      open={open}
      onClose={() => {
        setEditing(null)
        onClose()
      }}
      size={760}
      destroyOnHidden
      title={t('items.types')}
      footer={
        editing &&
        tab === 'types' && (
          <Flex justify="flex-end" gap={8}>
            <Button onClick={() => setEditing(null)}>{t('common.cancel')}</Button>
            <Button type="primary" loading={save.isPending} onClick={() => form.submit()}>
              {t('common.save')}
            </Button>
          </Flex>
        )
      }
    >
      <Tabs
        activeKey={tab}
        onChange={(key) => setTab(key as 'types' | 'lookups')}
        items={[
          { key: 'types', label: t('items.typesTab'), children: editing ? typeEditor : typesList },
          { key: 'lookups', label: t('items.lookupsTab'), children: <LookupLists /> },
        ]}
      />
    </Drawer>
  )
}

/** Довідники: дерево значень, нове значення / підзначення, деактивація (видалення немає). */
function LookupLists() {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const lists = useLookupLists()
  const saveList = useSaveLookupList()
  const saveValue = useSaveLookupValue()
  const [listForm] = Form.useForm<{ code: string; name: string }>()
  const [valueForm] = Form.useForm<{ code: string; label: string }>()
  const [adding, setAdding] = useState<{ list: LookupList; parentId?: string } | null>(null)
  const required = [{ required: true, message: t('validation.required') }]
  const onError = (form: typeof listForm | typeof valueForm) => (error: Error) => {
    if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
  }

  const toggle = (list: LookupList, value: LookupValue) =>
    saveValue.mutate(
      { listId: list.id, valueId: value.id, body: { code: value.code, label: value.label, active: !value.active } },
      { onError: (e) => message.error(errorMessage(e, t)) },
    )

  const tree = (list: LookupList, parent?: string): TreeDataNode[] =>
    list.values
      .filter((v) => (v.parentId ?? undefined) === parent)
      .map((v) => ({
        key: v.id,
        title: (
          <Flex gap={8} align="center">
            <span style={{ opacity: v.active ? 1 : 0.5 }}>
              {localized(v.label, lang)} <Typography.Text type="secondary">({v.code})</Typography.Text>
            </span>
            {!v.active && <Tag>{t('items.inactive')}</Tag>}
            <Button size="small" type="link" onClick={() => setAdding({ list, parentId: v.id })}>
              {t('items.addChild')}
            </Button>
            <Button size="small" type="link" onClick={() => toggle(list, v)}>
              {v.active ? t('items.deactivate') : t('items.activate')}
            </Button>
          </Flex>
        ),
        children: tree(list, v.id),
      }))

  return (
    <Flex vertical gap={16}>
      <Form
        form={listForm}
        layout="inline"
        onFinish={(v) =>
          saveList.mutate(
            { body: { code: v.code, name: { [lang]: v.name } } },
            { onSuccess: () => listForm.resetFields(), onError: onError(listForm) },
          )
        }
      >
        <Form.Item name="name" rules={required}>
          <Input placeholder={t('items.name')} />
        </Form.Item>
        <Form.Item name="code" rules={required}>
          <Input placeholder={t('items.code')} style={{ width: 140 }} />
        </Form.Item>
        <Button htmlType="submit" icon={<PlusOutlined />} loading={saveList.isPending}>
          {t('items.newList')}
        </Button>
      </Form>
      {(lists.data ?? []).map((list) => (
        <div key={list.id} data-testid={`lookup-${list.code}`}>
          <Flex justify="space-between" align="center">
            <Typography.Text strong>
              {localized(list.name, lang)} <Typography.Text type="secondary">({list.code})</Typography.Text>
            </Typography.Text>
            <Button size="small" icon={<PlusOutlined />} onClick={() => setAdding({ list })}>
              {t('items.newValue')}
            </Button>
          </Flex>
          <Tree selectable={false} defaultExpandAll treeData={tree(list)} />
          {adding?.list.id === list.id && (
            <Form
              form={valueForm}
              layout="inline"
              style={{ marginTop: 8 }}
              onFinish={(v) =>
                saveValue.mutate(
                  { listId: list.id, body: { parentId: adding.parentId, code: v.code, label: { [lang]: v.label } } },
                  {
                    onSuccess: () => {
                      valueForm.resetFields()
                      setAdding(null)
                    },
                    onError: onError(valueForm),
                  },
                )
              }
            >
              <Form.Item name="label" rules={required}>
                <Input placeholder={t('items.name')} />
              </Form.Item>
              <Form.Item name="code" rules={required}>
                <Input placeholder={t('items.code')} style={{ width: 140 }} />
              </Form.Item>
              <Button htmlType="submit" type="primary" loading={saveValue.isPending}>
                {t('common.save')}
              </Button>
              <Button onClick={() => setAdding(null)}>{t('common.cancel')}</Button>
            </Form>
          )}
        </div>
      ))}
    </Flex>
  )
}
