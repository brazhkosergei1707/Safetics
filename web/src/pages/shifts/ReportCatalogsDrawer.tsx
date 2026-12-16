import { DownloadOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons'
import { App, Button, Drawer, Flex, Form, Input, InputNumber, Select, Switch, Table, Tabs, Tag, Typography, Upload } from 'antd'
import { useQueryClient } from '@tanstack/react-query'
import { downloadFile, uploadFile } from '../../api/files'
import { type ImportResult, ImportPreviewModal } from '../../components/ImportPreviewModal'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import {
  type ActivityCategory,
  type ActivityCode,
  type ConsumableItem,
  useActivityCodes,
  useArchiveActivityCode,
  useArchiveConsumableItem,
  useConsumableItems,
  useSaveActivityCode,
  useSaveConsumableItem,
} from '../../api/reportCatalogs'
import { FieldsEditor } from '../../components/FieldsEditor'
import { type FieldFormValues, fieldsFromForm, fieldsToForm } from '../../components/fieldsForm'
import { localized } from '../../i18n/localized'
import { useItemTypes } from '../../api/items'
import { CODE_UNITS, unitLabel, VOLUME_KINDS } from './volume'

const CATEGORIES: ActivityCategory[] = ['productive', 'contractor_npt', 'client_standby', 'other']
const CATEGORY_COLORS: Record<ActivityCategory, string> = {
  productive: 'green',
  contractor_npt: 'red',
  client_standby: 'orange',
  other: 'default',
}

interface CodeForm {
  code: string
  name: string
  category: ActivityCategory
  billable: boolean
  volumeKind: ActivityCode['volumeKind']
  unit?: ActivityCode['unit']
  lineFields?: FieldFormValues[]
  itemTypeId?: string
  itemStatus?: string
  sortOrder?: number
}

interface ItemForm {
  code: string
  name: string
  unit: string
  serialTracked: boolean
  fuel: boolean
  activityCodeIds?: string[]
}

/** Довідники рапорту: коди операцій (з категорією й «оплачуваний») і позиції витрат. catalog.manage. */
export function ReportCatalogsDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const codes = useActivityCodes(true, open)
  const items = useConsumableItems(true, open)
  const saveCode = useSaveActivityCode()
  const saveItem = useSaveConsumableItem()
  const archiveCode = useArchiveActivityCode()
  const codeById = new Map((codes.data ?? []).map((c) => [c.id, c]))
  const queryClient = useQueryClient()
  const [importFile, setImportFile] = useState<File>()
  const [preview, setPreview] = useState<ImportResult>()
  const [importing, setImporting] = useState(false)
  const runImport = (file: File, dryRun: boolean) => {
    setImporting(true)
    uploadFile<ImportResult>('/api/v1/consumable-items/import', file, { dryRun: String(dryRun) })
      .then((result) => {
        if (dryRun) {
          setImportFile(file)
          setPreview(result)
        } else {
          message.success(t('import.done', { created: result.created, updated: result.updated }))
          setPreview(undefined)
          void queryClient.invalidateQueries({ queryKey: ['consumable-items'] })
        }
      })
      .catch((e: Error) => message.error(errorMessage(e, t)))
      .finally(() => setImporting(false))
  }
  const archiveItem = useArchiveConsumableItem()
  const [tab, setTab] = useState<'codes' | 'items'>('codes')
  const [editingCode, setEditingCode] = useState<{ code?: ActivityCode } | null>(null)
  const [editingItem, setEditingItem] = useState<{ item?: ConsumableItem } | null>(null)
  const [codeForm] = Form.useForm<CodeForm>()
  const [itemForm] = Form.useForm<ItemForm>()
  const required = [{ required: true, message: t('validation.required') }]
  const editing = tab === 'codes' ? editingCode : editingItem
  const volumeKind = Form.useWatch('volumeKind', codeForm) as CodeForm['volumeKind'] | undefined
  const itemTypeId = Form.useWatch('itemTypeId', codeForm) as string | undefined
  const itemTypes = useItemTypes(true, volumeKind === 'items')
  const itemType = (itemTypes.data ?? []).find((x) => x.id === itemTypeId)

  const startCode = (code?: ActivityCode) => {
    codeForm.resetFields()
    codeForm.setFieldsValue(
      code
        ? {
            code: code.code,
            name: localized(code.name, lang),
            category: code.category,
            billable: code.billable,
            volumeKind: code.volumeKind,
            unit: code.unit ?? undefined,
            lineFields: fieldsToForm(code.lineFields, lang),
            itemTypeId: code.itemTypeId ?? undefined,
            itemStatus: code.itemStatus ?? undefined,
            sortOrder: code.sortOrder,
          }
        : { category: 'productive', billable: true, volumeKind: 'none', lineFields: [] },
    )
    setEditingCode({ code })
  }

  const startItem = (item?: ConsumableItem) => {
    itemForm.resetFields()
    itemForm.setFieldsValue(
      item
        ? {
            code: item.code,
            name: localized(item.name, lang),
            unit: item.unit,
            serialTracked: item.serialTracked,
            fuel: item.fuel,
            activityCodeIds: item.activityCodeIds,
          }
        : { serialTracked: false, fuel: false },
    )
    setEditingItem({ item })
  }

  const onError = (form: typeof codeForm | typeof itemForm) => (error: Error) => {
    if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
  }

  const submitCode = (values: CodeForm) =>
    saveCode.mutate(
      {
        id: editingCode?.code?.id,
        body: {
          code: values.code,
          name: { ...(editingCode?.code?.name ?? {}), [lang]: values.name },
          category: values.category,
          billable: values.billable,
          volumeKind: values.volumeKind,
          unit:
            values.volumeKind === 'none'
              ? undefined
              : values.volumeKind === 'interval'
                ? 'm'
                : values.volumeKind === 'items'
                  ? 'pcs'
                  : values.unit,
          itemTypeId: values.volumeKind === 'items' ? values.itemTypeId : undefined,
          itemStatus: values.volumeKind === 'items' ? values.itemStatus : undefined,
          lineFields: values.volumeKind === 'none' ? [] : fieldsFromForm(values.lineFields, lang),
          sortOrder: values.sortOrder,
        },
      },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          setEditingCode(null)
        },
        onError: onError(codeForm),
      },
    )

  const submitItem = (values: ItemForm) =>
    saveItem.mutate(
      {
        id: editingItem?.item?.id,
        body: {
          code: values.code,
          name: { ...(editingItem?.item?.name ?? {}), [lang]: values.name },
          unit: values.unit,
          serialTracked: values.serialTracked,
          fuel: values.fuel,
          activityCodeIds: values.activityCodeIds ?? [],
        },
      },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          setEditingItem(null)
        },
        onError: onError(itemForm),
      },
    )

  const close = () => {
    setEditingCode(null)
    setEditingItem(null)
    onClose()
  }

  const footer = editing && (
    <Flex justify="flex-end" gap={8}>
      <Button onClick={() => (tab === 'codes' ? setEditingCode(null) : setEditingItem(null))}>{t('common.cancel')}</Button>
      <Button
        type="primary"
        loading={saveCode.isPending || saveItem.isPending}
        onClick={() => (tab === 'codes' ? codeForm.submit() : itemForm.submit())}
      >
        {t('common.save')}
      </Button>
    </Flex>
  )

  const codesList = (
    <>
      <Flex justify="flex-end" style={{ marginBottom: 12 }}>
        <Button icon={<PlusOutlined />} onClick={() => startCode()}>
          {t('reportCatalogs.newCode')}
        </Button>
      </Flex>
      <Table<ActivityCode>
        rowKey="id"
        size="small"
        pagination={false}
        loading={codes.isPending}
        dataSource={codes.data ?? []}
        columns={[
          { title: t('projects.code'), dataIndex: 'code', width: 130 },
          {
            title: t('projects.name'),
            key: 'name',
            render: (_, c) => (
              <Flex gap={6} align="center">
                {localized(c.name, lang)}
                {c.archived && <Tag>{t('validation.archived')}</Tag>}
              </Flex>
            ),
          },
          {
            title: t('reportCatalogs.category'),
            dataIndex: 'category',
            render: (category: ActivityCategory) => (
              <Tag color={CATEGORY_COLORS[category]}>{t(`reportCatalogs.categories.${category}`)}</Tag>
            ),
          },
          {
            title: t('reportCatalogs.billable'),
            dataIndex: 'billable',
            render: (billable: boolean) => (billable ? t('common.yes') : t('common.no')),
          },
          {
            title: t('reportCatalogs.volumeKind'),
            key: 'volumeKind',
            render: (_, c) =>
              c.volumeKind === 'none' ? '' : `${t(`reportCatalogs.volumeKinds.${c.volumeKind}`)}, ${unitLabel(t, c.unit)}`,
          },
          {
            key: 'actions',
            align: 'right',
            render: (_, c) => (
              <Flex gap={4} justify="flex-end">
                <Button size="small" type="link" onClick={() => startCode(c)}>
                  {t('common.edit')}
                </Button>
                <Button size="small" type="link" onClick={() => archiveCode.mutate({ id: c.id, restore: c.archived })}>
                  {c.archived ? t('customers.restore') : t('assets.archive')}
                </Button>
              </Flex>
            ),
          },
        ]}
      />
    </>
  )

  const codeEditor = (
    <Form<CodeForm> form={codeForm} layout="vertical" onFinish={submitCode} requiredMark="optional">
      <Flex gap={12} wrap>
        <Form.Item name="code" label={t('projects.code')} rules={required} extra={t('reportCatalogs.codeHint')}>
          <Input disabled={!!editingCode?.code} style={{ width: 180 }} />
        </Form.Item>
        <Form.Item name="name" label={t('projects.name')} rules={required} style={{ flex: 1, minWidth: 220 }}>
          <Input />
        </Form.Item>
      </Flex>
      <Flex gap={12} wrap>
        <Form.Item name="category" label={t('reportCatalogs.category')} rules={required} extra={t('reportCatalogs.categoryHint')}>
          <Select
            style={{ width: 280 }}
            options={CATEGORIES.map((c) => ({ value: c, label: t(`reportCatalogs.categories.${c}`) }))}
            onChange={(c: ActivityCategory) => codeForm.setFieldValue('billable', c === 'productive' || c === 'client_standby')}
          />
        </Form.Item>
        <Form.Item name="billable" label={t('reportCatalogs.billable')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="sortOrder" label={t('reportCatalogs.sortOrder')}>
          <InputNumber min={0} style={{ width: 100 }} />
        </Form.Item>
      </Flex>
      <Flex gap={12} wrap>
        <Form.Item name="volumeKind" label={t('reportCatalogs.volumeKind')} extra={t('reportCatalogs.volumeKindHint')}>
          <Select
            style={{ width: 240 }}
            options={VOLUME_KINDS.map((k) => ({ value: k, label: t(`reportCatalogs.volumeKinds.${k}`) }))}
            onChange={(k: CodeForm['volumeKind']) => {
              if (k === 'interval') codeForm.setFieldValue('unit', 'm')
              if (k === 'items') codeForm.setFieldValue('unit', 'pcs')
            }}
          />
        </Form.Item>
        {volumeKind && volumeKind !== 'none' && (
          <Form.Item
            name="unit"
            label={t('reportCatalogs.volumeUnit')}
            extra={t('reportCatalogs.volumeUnitHint')}
            rules={volumeKind === 'interval' || volumeKind === 'items' ? undefined : required}
          >
            <Select
              style={{ width: 160 }}
              disabled={volumeKind === 'interval' || volumeKind === 'items'}
              options={CODE_UNITS.map((u) => ({ value: u, label: unitLabel(t, u) }))}
            />
          </Form.Item>
        )}
      </Flex>
      {volumeKind === 'items' && (
        <Flex gap={12} wrap>
          <Form.Item name="itemTypeId" label={t('reportCatalogs.itemType')} rules={required}>
            <Select
              style={{ width: 240 }}
              loading={itemTypes.isPending}
              onChange={() => codeForm.setFieldValue('itemStatus', undefined)}
              options={(itemTypes.data ?? [])
                .filter((x) => !x.archived || x.id === itemTypeId)
                .map((x) => ({ value: x.id, label: localized(x.name, lang) }))}
            />
          </Form.Item>
          <Form.Item name="itemStatus" label={t('reportCatalogs.itemStatus')} extra={t('reportCatalogs.itemStatusHint')}>
            <Select
              allowClear
              style={{ width: 240 }}
              placeholder={t('items.actions.create')}
              options={(itemType?.statuses ?? []).map((st) => ({ value: st.code, label: localized(st.label, lang) }))}
            />
          </Form.Item>
        </Flex>
      )}
      {volumeKind && volumeKind !== 'none' && (
        <Form.Item label={t('reportCatalogs.lineFields')} extra={t('reportCatalogs.lineFieldsHint')}>
          <FieldsEditor form={codeForm} name="lineFields" />
        </Form.Item>
      )}
    </Form>
  )

  const itemsList = (
    <>
      <Flex justify="flex-end" gap={8} wrap style={{ marginBottom: 12 }}>
        <Button
          icon={<DownloadOutlined />}
          onClick={() =>
            void downloadFile('/api/v1/consumable-items/import-template', {}, 'safetics-consumable-items.xlsx').catch((e: Error) =>
              message.error(errorMessage(e, t)),
            )
          }
        >
          {t('import.template')}
        </Button>
        <Upload
          accept=".xlsx,.csv"
          showUploadList={false}
          beforeUpload={(file) => {
            runImport(file, true)
            return false
          }}
        >
          <Button icon={<UploadOutlined />} loading={importing} data-testid="items-import">
            {t('import.fromExcel')}
          </Button>
        </Upload>
        <Button icon={<PlusOutlined />} onClick={() => startItem()}>
          {t('reportCatalogs.newItem')}
        </Button>
      </Flex>
      <ImportPreviewModal
        result={preview}
        loading={importing}
        columns={{
          code: t('projects.code'),
          name: t('projects.name'),
          unit: t('reportCatalogs.unit'),
          activityCodes: t('reportCatalogs.itemCodes'),
          serialTracked: t('reportCatalogs.serialTracked'),
          fuel: t('reportCatalogs.fuel'),
        }}
        onImport={() => importFile && runImport(importFile, false)}
        onClose={() => setPreview(undefined)}
      />
      <Table<ConsumableItem>
        rowKey="id"
        size="small"
        pagination={false}
        loading={items.isPending}
        dataSource={items.data ?? []}
        columns={[
          { title: t('projects.code'), dataIndex: 'code', width: 140 },
          {
            title: t('projects.name'),
            key: 'name',
            render: (_, item) => (
              <Flex gap={6} align="center">
                {localized(item.name, lang)}
                {item.archived && <Tag>{t('validation.archived')}</Tag>}
              </Flex>
            ),
          },
          { title: t('reportCatalogs.unit'), dataIndex: 'unit', width: 80 },
          {
            title: t('reportCatalogs.itemCodes'),
            key: 'codes',
            render: (_, item) =>
              item.activityCodeIds.length === 0 ? (
                <Typography.Text type="secondary">{t('reportCatalogs.generalItem')}</Typography.Text>
              ) : (
                <Flex gap={4} wrap>
                  {item.activityCodeIds.map((id) => (
                    <Tag key={id}>{codeById.get(id)?.code ?? '…'}</Tag>
                  ))}
                </Flex>
              ),
          },
          {
            title: t('reportCatalogs.serialTracked'),
            dataIndex: 'serialTracked',
            render: (serial: boolean) => (serial ? t('common.yes') : ''),
          },
          {
            title: t('reportCatalogs.fuel'),
            dataIndex: 'fuel',
            render: (fuel: boolean) => (fuel ? t('common.yes') : ''),
          },
          {
            key: 'actions',
            align: 'right',
            render: (_, item) => (
              <Flex gap={4} justify="flex-end">
                <Button size="small" type="link" onClick={() => startItem(item)}>
                  {t('common.edit')}
                </Button>
                <Button size="small" type="link" onClick={() => archiveItem.mutate({ id: item.id, restore: item.archived })}>
                  {item.archived ? t('customers.restore') : t('assets.archive')}
                </Button>
              </Flex>
            ),
          },
        ]}
      />
    </>
  )

  const itemEditor = (
    <Form<ItemForm> form={itemForm} layout="vertical" onFinish={submitItem} requiredMark="optional">
      <Flex gap={12} wrap>
        <Form.Item name="code" label={t('projects.code')} rules={required} extra={t('personnel.codeHint')}>
          <Input disabled={!!editingItem?.item} style={{ width: 180 }} />
        </Form.Item>
        <Form.Item name="name" label={t('projects.name')} rules={required} style={{ flex: 1, minWidth: 220 }}>
          <Input />
        </Form.Item>
      </Flex>
      <Flex gap={12} wrap>
        <Form.Item name="unit" label={t('reportCatalogs.unit')} rules={required} extra={t('reportCatalogs.unitHint')}>
          <Input maxLength={20} style={{ width: 120 }} />
        </Form.Item>
        <Form.Item name="serialTracked" label={t('reportCatalogs.serialTracked')} valuePropName="checked"
          extra={t('reportCatalogs.serialHint')}>
          <Switch />
        </Form.Item>
        <Form.Item name="fuel" label={t('reportCatalogs.fuel')} valuePropName="checked" extra={t('reportCatalogs.fuelHint')}>
          <Switch />
        </Form.Item>
      </Flex>
      <Form.Item name="activityCodeIds" label={t('reportCatalogs.itemCodes')} extra={t('reportCatalogs.itemCodesHint')}>
        <Select
          mode="multiple"
          allowClear
          data-testid="item-codes"
          showSearch={{ optionFilterProp: 'label' }}
          options={(codes.data ?? [])
            .filter((c) => !c.archived || editingItem?.item?.activityCodeIds.includes(c.id))
            .map((c) => ({ value: c.id, label: `${c.code} · ${localized(c.name, lang)}` }))}
        />
      </Form.Item>
    </Form>
  )

  return (
    <Drawer open={open} onClose={close} size={760} destroyOnHidden title={t('reportCatalogs.title')} footer={footer}>
      <Tabs
        activeKey={tab}
        onChange={(key) => setTab(key as 'codes' | 'items')}
        items={[
          { key: 'codes', label: t('reportCatalogs.codes'), children: editingCode ? codeEditor : codesList },
          { key: 'items', label: t('reportCatalogs.items'), children: editingItem ? itemEditor : itemsList },
        ]}
      />
    </Drawer>
  )
}
