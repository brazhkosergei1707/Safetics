import { App, Button, Card, DatePicker, Flex, Form, Input, Modal, Segmented, Select, Table, Tag, Timeline, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useAssets } from '../../api/assets'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { type SerialUnit, type Warehouse, useSerialAction, useSerialHistory, useSerialResource, useSerials } from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import { ResourceView } from './ResourceView'
import type { SerialItemOption } from './serialItems'

const DATE = 'YYYY-MM-DD'
const STATUS_COLORS: Record<SerialUnit['status'], string> = {
  in_stock: 'green',
  in_transit: 'blue',
  installed: 'geekblue',
  written_off: 'default',
}
const day = (d?: string | null) => (d ? dayjs(d).format('DD.MM.YYYY') : '')

type Dialog = { kind: 'install' | 'remove' | 'writeOff' | 'history'; unit: SerialUnit }

/**
 * Серійні одиниці (коронки, розширювачі): пошук за номером, фільтри; на складі — «Встановити», «Списати»;
 * встановлена — «Зняти» (на склад або знос); історія номера. Дії — warehouse.manage.
 */
export function SerialsTab({ canManage, warehouses, itemOptions, label }: {
  canManage: boolean
  warehouses: Warehouse[]
  itemOptions: SerialItemOption[]
  label: (w: Warehouse) => string
}) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const [status, setStatus] = useState<string>('active')
  const [itemId, setItemId] = useState<string>()
  const [warehouseId, setWarehouseId] = useState<string>()
  const [q, setQ] = useState('')
  const units = useSerials({ status: status === 'active' || status === 'all' ? undefined : status, itemId, warehouseId, q })
  const [dialog, setDialog] = useState<Dialog>()
  const [view, setView] = useState<'units' | 'resource'>('units')
  const rows = (units.data ?? []).filter((u) => status !== 'active' || u.status !== 'written_off')

  const switcher = (
    <Segmented
      value={view}
      onChange={(v) => setView(v as 'units' | 'resource')}
      options={[
        { value: 'units', label: t('stock.serialUnits') },
        { value: 'resource', label: t('stock.resource') },
      ]}
    />
  )
  if (view === 'resource') {
    return (
      <Flex vertical gap={12}>
        {switcher}
        <ResourceView itemOptions={itemOptions} />
      </Flex>
    )
  }

  return (
    <Flex vertical gap={12}>
      {switcher}
      <Card size="small">
        <Flex gap={12} wrap align="center">
          <Input.Search allowClear placeholder={t('stock.serialSearch')} style={{ width: 220 }} onSearch={setQ} data-testid="serial-search" />
          <Segmented
            value={status}
            onChange={(v) => setStatus(v as string)}
            options={[
              { value: 'active', label: t('stock.serialActive') },
              { value: 'in_stock', label: t('stock.serialStatus.in_stock') },
              { value: 'installed', label: t('stock.serialStatus.installed') },
              { value: 'written_off', label: t('stock.serialStatus.written_off') },
              { value: 'all', label: t('projects.all') },
            ]}
          />
          <Select allowClear style={{ width: 220 }} placeholder={t('stock.allItems')} value={itemId} onChange={setItemId} options={itemOptions} />
          <Select
            allowClear
            style={{ width: 220 }}
            placeholder={t('stock.allWarehouses')}
            value={warehouseId}
            onChange={setWarehouseId}
            options={warehouses.map((w) => ({ value: w.id, label: label(w) }))}
          />
        </Flex>
      </Card>
      <Typography.Text type="secondary">{t('stock.serialsHint')}</Typography.Text>
      <Table<SerialUnit>
        rowKey="id"
        size="small"
        data-testid="stock-serials"
        loading={units.isPending}
        dataSource={rows}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        columns={[
          {
            title: t('stock.serialNo'),
            key: 'serial',
            render: (_, u) => (
              <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setDialog({ kind: 'history', unit: u })}>
                {u.serialNo}
              </Button>
            ),
          },
          { title: t('reports.item'), key: 'item', render: (_, u) => localized(u.itemName, lang) },
          {
            title: t('stock.status'),
            key: 'status',
            render: (_, u) => <Tag color={STATUS_COLORS[u.status]}>{t(`stock.serialStatus.${u.status}`)}</Tag>,
          },
          {
            title: t('stock.serialPlace'),
            key: 'place',
            render: (_, u) =>
              u.status === 'installed'
                ? `${u.assetCode ?? ''}${u.installedOn ? ` · ${day(u.installedOn)}` : ''}`
                : u.status === 'in_transit'
                  ? t('stock.transferN', { number: u.transferNumber })
                  : u.status === 'written_off'
                    ? day(u.writtenOffOn)
                    : u.projectCode
                      ? `${u.projectCode} · ${u.warehouseName}`
                      : (u.warehouseName ?? ''),
          },
          { title: t('stock.owner'), key: 'owner', render: (_, u) => (u.ownerName ? <Tag color="purple">{u.ownerName}</Tag> : '') },
          { title: t('stock.serialReceived'), key: 'received', render: (_, u) => day(u.receivedOn) },
          ...(canManage
            ? [
                {
                  key: 'actions',
                  align: 'right' as const,
                  render: (_: unknown, u: SerialUnit) => (
                    <Flex gap={4} justify="flex-end">
                      {u.status === 'in_stock' && (
                        <>
                          <Button size="small" onClick={() => setDialog({ kind: 'install', unit: u })}>
                            {t('stock.serialInstall')}
                          </Button>
                          <Button size="small" danger onClick={() => setDialog({ kind: 'writeOff', unit: u })}>
                            {t('stock.serialWriteOff')}
                          </Button>
                        </>
                      )}
                      {u.status === 'installed' && (
                        <Button size="small" onClick={() => setDialog({ kind: 'remove', unit: u })}>
                          {t('stock.serialRemove')}
                        </Button>
                      )}
                    </Flex>
                  ),
                },
              ]
            : []),
        ]}
      />
      {dialog?.kind === 'history' && <HistoryModal unit={dialog.unit} onClose={() => setDialog(undefined)} />}
      {dialog && dialog.kind !== 'history' && (
        <ActionModal dialog={dialog} warehouses={warehouses} label={label} onClose={() => setDialog(undefined)} />
      )}
    </Flex>
  )
}

function HistoryModal({ unit, onClose }: { unit: SerialUnit; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const history = useSerialHistory(unit.id)
  const resource = useSerialResource(unit.id).data
  return (
    <Modal open title={`${unit.serialNo} · ${localized(unit.itemName, i18n.language)}`} footer={null} onCancel={onClose}>
      {resource && (
        <Typography.Paragraph data-testid="serial-resource-line">
          {t('stock.resourceLine', { shifts: resource.shifts, metres: Math.round(resource.metres * 10) / 10 })}
        </Typography.Paragraph>
      )}
      <Timeline
        data-testid="serial-history"
        items={(history.data ?? []).map((e) => ({
          content: (
            <Flex vertical>
              <Typography.Text strong>
                {day(e.happenedOn)} · {t(`stock.serialEvent.${e.kind}`)}
              </Typography.Text>
              <Typography.Text type="secondary">
                {[e.warehouseName, e.assetCode, e.transferNumber != null ? t('stock.transferN', { number: e.transferNumber }) : undefined, e.comment, e.createdByName]
                  .filter(Boolean)
                  .join(' · ')}
              </Typography.Text>
            </Flex>
          ),
        }))}
      />
    </Modal>
  )
}

interface ActionForm {
  date: Dayjs
  assetId?: string
  writeOff?: boolean
  warehouseId?: string
  comment?: string
}

function ActionModal({ dialog, warehouses, label, onClose }: {
  dialog: Dialog
  warehouses: Warehouse[]
  label: (w: Warehouse) => string
  onClose: () => void
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<ActionForm>()
  const action = useSerialAction()
  const assets = useAssets({}, dialog.kind === 'install')
  const writeOff = Form.useWatch('writeOff', form) as boolean | undefined
  const { unit } = dialog
  const required = [{ required: true, message: t('validation.required') }]
  const title =
    dialog.kind === 'install' ? t('stock.serialInstall') : dialog.kind === 'remove' ? t('stock.serialRemove') : t('stock.serialWriteOff')

  const onFinish = (v: ActionForm) => {
    const date = v.date.format(DATE)
    const request =
      dialog.kind === 'install'
        ? ({ kind: 'install', id: unit.id, body: { assetId: v.assetId!, date, comment: v.comment } } as const)
        : dialog.kind === 'remove'
          ? ({ kind: 'remove', id: unit.id, body: { date, writeOff: !!v.writeOff, warehouseId: v.warehouseId, comment: v.comment } } as const)
          : ({ kind: 'writeOff', id: unit.id, body: { date, reason: v.comment ?? '' } } as const)
    action.mutate(request, {
      onSuccess: () => {
        message.success(t('common.saved'))
        onClose()
      },
      onError: (error) => {
        if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
      },
    })
  }

  return (
    <Modal
      open
      title={`${title}: ${unit.serialNo}`}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.save')}
      okButtonProps={{ danger: dialog.kind === 'writeOff' || (dialog.kind === 'remove' && !!writeOff) }}
      confirmLoading={action.isPending}
    >
      <Form<ActionForm>
        form={form}
        name="serial-action"
        layout="vertical"
        onFinish={onFinish}
        requiredMark="optional"
        initialValues={{ date: dayjs(), writeOff: false, warehouseId: unit.warehouseId ?? undefined }}
      >
        {dialog.kind === 'install' && (
          <Form.Item name="assetId" label={t('stock.serialAsset')} rules={required}>
            <Select
              showSearch={{ optionFilterProp: 'label' }}
              options={(assets.data?.items ?? [])
                .filter((a) => !a.archived)
                .map((a) => ({ value: a.id, label: a.name ? `${a.code} · ${a.name}` : a.code }))}
            />
          </Form.Item>
        )}
        {dialog.kind === 'remove' && (
          <>
            <Form.Item name="writeOff">
              <Segmented
                options={[
                  { value: false, label: t('stock.serialToStock') },
                  { value: true, label: t('stock.serialWornOut') },
                ]}
              />
            </Form.Item>
            {!writeOff && (
              <Form.Item name="warehouseId" label={t('stock.warehouse')} rules={required}>
                <Select showSearch={{ optionFilterProp: 'label' }} options={warehouses.map((w) => ({ value: w.id, label: label(w) }))} />
              </Form.Item>
            )}
          </>
        )}
        <Form.Item name="date" label={t('stock.date')} rules={required}>
          <DatePicker format="DD.MM.YYYY" allowClear={false} />
        </Form.Item>
        <Form.Item
          name="comment"
          label={dialog.kind === 'install' || (dialog.kind === 'remove' && !writeOff) ? t('reports.comment') : t('stock.reason')}
          rules={dialog.kind === 'writeOff' || (dialog.kind === 'remove' && writeOff) ? required : undefined}
        >
          <Input />
        </Form.Item>
      </Form>
    </Modal>
  )
}
