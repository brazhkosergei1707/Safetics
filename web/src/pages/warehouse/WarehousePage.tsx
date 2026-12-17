import { DeleteOutlined, DownloadOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons'
import {
  App,
  Button,
  Card,
  DatePicker,
  Dropdown,
  Flex,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
  Upload,
  Alert,
} from 'antd'
import type { Dayjs } from 'dayjs'
import dayjs from 'dayjs'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { downloadFile, uploadFile } from '../../api/files'
import type { Schemas } from '../../api/client'
import { useProjectEquipment, useProjects } from '../../api/projects'
import { useCustomers } from '../../api/customers'
import { useConsumableItems } from '../../api/reportCatalogs'
import {
  type Balance,
  type Movement,
  type StockFilter,
  type Warehouse,
  downloadMovements,
  useArchiveWarehouse,
  useBalances,
  useInventory,
  useMovements,
  useReceive,
  useSaveWarehouse,
  useWarehouses,
} from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import { ForecastTab } from './ForecastTab'
import { FuelTab } from './FuelTab'
import { InventorySerials, ReceiptSerials } from './SerialFields'
import { type SerialItemOption, isSerial } from './serialItems'
import { SerialsTab } from './SerialsTab'
import { RequestsTab, type TransferPreset, TransferModal, TransfersTab } from './TransfersTab'

const DATE = 'YYYY-MM-DD'
const amount = (value: number, lang: string) => value.toLocaleString(lang === 'uk' ? 'uk-UA' : 'en-GB', { maximumFractionDigits: 3 })

/**
 * Склад: залишки позицій витрат по складах, журнал рухів (надходження, витрати з рапортів і задач, сторно,
 * інвентаризація) з експортом, склади (центральний і склади проєктів). Дії — warehouse.receipt / inventory / transfer /
 * request / serial; склади й налаштування — warehouse.manage.
 */
export function WarehousePage() {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const { data: session } = useSession()
  // Налаштування (склади, мінімуми, паливо) — warehouse.manage; дії — окремими дозволами
  const canManage = hasPermission(session, 'warehouse.manage')
  const can = {
    receipt: hasPermission(session, 'warehouse.receipt'),
    inventory: hasPermission(session, 'warehouse.inventory'),
    transfer: hasPermission(session, 'warehouse.transfer'),
    request: hasPermission(session, 'warehouse.request'),
    serial: hasPermission(session, 'warehouse.serial'),
  }
  const warehouses = useWarehouses(true)
  const projects = useProjects()
  const items = useConsumableItems(true)
  const [tab, setTab] = useState('balances')
  const [filter, setFilter] = useState<StockFilter>({})
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>([dayjs().subtract(1, 'month').startOf('month'), dayjs()])
  const movementFilter: StockFilter = { ...filter, from: range?.[0].format(DATE), to: range?.[1].format(DATE) }
  const balances = useBalances(filter)
  const movements = useMovements(movementFilter)
  const [receipt, setReceipt] = useState<{ preset?: ReceiptPreset } | null>(null)
  const [transfer, setTransfer] = useState<TransferPreset | null>(null)
  const [inventory, setInventory] = useState<InventoryTarget | null>(null)
  const [editing, setEditing] = useState<{ warehouse?: Warehouse } | null>(null)
  const archive = useArchiveWarehouse()

  const activeWarehouses = (warehouses.data ?? []).filter((w) => !w.archived)
  const warehouseLabel = (w: Pick<Warehouse, 'name' | 'central' | 'projectCode'>) =>
    w.central ? t('stock.central') : `${w.projectCode ?? ''} · ${w.name}`
  const warehouseOptions = (list: Warehouse[]) => list.map((w) => ({ value: w.id, label: warehouseLabel(w) }))
  const itemOptions: SerialItemOption[] = (items.data ?? []).map((i) => ({
    value: i.id,
    label: `${localized(i.name, lang)} (${i.unit})`,
    serial: i.serialTracked,
  }))
  // Власник залишку: порожньо — компанія, інакше замовник (давальницьке)
  const customers = useCustomers({}, can.receipt || can.inventory || can.transfer)
  const ownerOptions = (customers.data ?? []).map((c) => ({ value: c.id, label: c.name }))

  const filters = (
    <Card size="small">
      <Flex gap={12} wrap align="center">
        <Select
          allowClear
          data-testid="stock-warehouse"
          style={{ width: 240 }}
          placeholder={t('stock.allWarehouses')}
          value={filter.warehouseId}
          onChange={(warehouseId: string | undefined) => setFilter((f) => ({ ...f, warehouseId }))}
          options={warehouseOptions(warehouses.data ?? [])}
        />
        <Select
          allowClear
          showSearch={{ optionFilterProp: 'label' }}
          style={{ width: 180 }}
          placeholder={t('items.allProjects')}
          value={filter.projectId}
          onChange={(projectId: string | undefined) => setFilter((f) => ({ ...f, projectId }))}
          options={(projects.data ?? []).map((p) => ({ value: p.id, label: p.code }))}
        />
        <Select
          allowClear
          showSearch={{ optionFilterProp: 'label' }}
          style={{ width: 240 }}
          placeholder={t('stock.allItems')}
          value={filter.itemId}
          onChange={(itemId: string | undefined) => setFilter((f) => ({ ...f, itemId }))}
          options={itemOptions}
        />
        {tab === 'movements' && (
          <DatePicker.RangePicker
            format="DD.MM.YYYY"
            value={range}
            onChange={(value) => setRange(value && value[0] && value[1] ? [value[0], value[1]] : null)}
          />
        )}
        {tab === 'movements' && (
          <Dropdown
            menu={{
              items: [
                { key: 'xlsx', label: 'XLSX' },
                { key: 'csv', label: 'CSV' },
              ],
              onClick: ({ key }) =>
                void downloadMovements(movementFilter, key as 'csv' | 'xlsx').catch(() => message.error(t('errors.serverUnavailable'))),
            }}
          >
            <Button icon={<DownloadOutlined />}>{t('stock.export')}</Button>
          </Dropdown>
        )}
      </Flex>
    </Card>
  )

  const balanceTable = (
    <Table<Balance>
      rowKey={(r) => `${r.warehouseId}-${r.itemId}`}
      size="small"
      data-testid="stock-balances"
      loading={balances.isPending}
      dataSource={balances.data ?? []}
      pagination={{ pageSize: 50, hideOnSinglePage: true }}
      locale={{ emptyText: t('stock.noBalances') }}
      columns={[
        { title: t('stock.warehouse'), key: 'warehouse', render: (_, r) => warehouseLabel({ name: r.warehouseName, central: r.central, projectCode: r.projectCode }) },
        { title: t('projects.code'), dataIndex: 'itemCode', width: 140 },
        { title: t('reports.item'), key: 'item', render: (_, r) => localized(r.itemName, lang) },
        {
          title: t('stock.owner'),
          key: 'owner',
          render: (_, r) => (r.ownerName ? <Tag color="purple">{r.ownerName}</Tag> : t('stock.ownCompany')),
        },
        {
          title: t('stock.quantity'),
          key: 'quantity',
          align: 'right',
          render: (_, r) => (
            <Typography.Text type={r.quantity < 0 ? 'danger' : undefined} data-testid={`balance-${r.itemCode}`}>
              {amount(r.quantity, lang)} {r.unit}
            </Typography.Text>
          ),
        },
        {
          title: t('stock.inTransit'),
          key: 'transit',
          align: 'right',
          render: (_, r) => (r.inTransit ? `${amount(r.inTransit, lang)} ${r.unit}` : ''),
        },
        ...(can.inventory
          ? [
              {
                key: 'actions',
                align: 'right' as const,
                render: (_: unknown, r: Balance) => (
                  <Button size="small" type="link" onClick={() => setInventory({ warehouseId: r.warehouseId, itemId: r.itemId, current: r.quantity, ownerCustomerId: r.ownerCustomerId })}>
                    {t('stock.inventory')}
                  </Button>
                ),
              },
            ]
          : []),
      ]}
    />
  )

  const kindText = (m: Movement) => {
    if (m.kind === 'receipt') return <Tag color="green">{t('stock.kinds.receipt')}</Tag>
    if (m.kind === 'inventory') return <Tag color="purple">{t('stock.kinds.inventory')}</Tag>
    if (m.kind === 'transfer_out')
      return <Tag color="blue">{t(m.reversal ? 'stock.kinds.transferCancelled' : 'stock.kinds.transferOut')}</Tag>
    if (m.kind === 'transfer_in') return <Tag color="cyan">{t('stock.kinds.transferIn')}</Tag>
    if (m.kind === 'install') return <Tag color="geekblue">{t('stock.kinds.install')}</Tag>
    if (m.kind === 'uninstall') return <Tag color="lime">{t('stock.kinds.uninstall')}</Tag>
    if (m.kind === 'write_off') return <Tag color="red">{t('stock.kinds.writeOff')}</Tag>
    if (m.reversal) return <Tag>{t(m.kind === 'report' ? 'stock.kinds.reportReversal' : 'stock.kinds.taskReversal')}</Tag>
    return <Tag color="orange">{t(m.kind === 'report' ? 'stock.kinds.report' : 'stock.kinds.task')}</Tag>
  }
  const documentText = (m: Movement) => {
    if (m.shiftId) return `${t('stock.reportOf')} ${m.assetCode ?? ''} · ${dayjs(m.shiftDate).format('DD.MM.YYYY')} ${m.shiftName ?? ''}`
    if (m.taskNumber != null) return `#${m.taskNumber} ${m.taskTitle ?? ''}`
    if (m.transferNumber != null) return t('stock.transferN', { number: m.transferNumber })
    return [m.document, m.requestNumber != null ? t('stock.requestN', { number: m.requestNumber }) : undefined].filter(Boolean).join(' · ')
  }

  const movementTable = (
    <Table<Movement>
      rowKey="id"
      size="small"
      data-testid="stock-movements"
      loading={movements.isPending}
      dataSource={movements.data ?? []}
      pagination={{ pageSize: 50, hideOnSinglePage: true }}
      columns={[
        { title: t('stock.date'), dataIndex: 'happenedOn', width: 110, render: (d: string) => dayjs(d).format('DD.MM.YYYY') },
        { title: t('stock.movement'), key: 'kind', width: 170, render: (_, m) => kindText(m) },
        { title: t('stock.warehouse'), dataIndex: 'warehouseName' },
        { title: t('reports.item'), key: 'item', render: (_, m) => localized(m.itemName, lang) },
        {
          title: t('stock.quantity'),
          key: 'quantity',
          align: 'right',
          render: (_, m) => (
            <Typography.Text type={m.quantity < 0 ? 'danger' : 'success'}>
              {m.quantity > 0 ? '+' : ''}
              {amount(m.quantity, lang)} {m.unit}
            </Typography.Text>
          ),
        },
        { title: t('stock.document'), key: 'document', render: (_, m) => documentText(m) },
        { title: t('stock.owner'), key: 'owner', render: (_, m) => (m.ownerName ? <Tag color="purple">{m.ownerName}</Tag> : '') },
        { title: t('reports.comment'), dataIndex: 'comment' },
        { title: t('stock.author'), dataIndex: 'createdByName', width: 160 },
      ]}
    />
  )

  const warehouseTable = (
    <Table<Warehouse>
      rowKey="id"
      size="small"
      data-testid="stock-warehouses"
      loading={warehouses.isPending}
      dataSource={warehouses.data ?? []}
      pagination={false}
      columns={[
        {
          title: t('stock.warehouse'),
          key: 'name',
          render: (_, w) => (
            <Flex gap={6} align="center" wrap>
              {w.central ? t('stock.central') : w.name}
              {w.isDefault && <Tag color="blue">{t('stock.default')}</Tag>}
              {w.archived && <Tag>{t('validation.archived')}</Tag>}
            </Flex>
          ),
        },
        { title: t('projects.code'), dataIndex: 'projectCode', width: 140 },
        { title: t('stock.asset'), dataIndex: 'assetCode', width: 160 },
        ...(canManage
          ? [
              {
                key: 'actions',
                align: 'right' as const,
                render: (_: unknown, w: Warehouse) => (
                  <Flex gap={4} justify="flex-end">
                    {!w.central && (
                      <Button size="small" type="link" onClick={() => setEditing({ warehouse: w })}>
                        {t('common.edit')}
                      </Button>
                    )}
                    {!w.central && (
                      <Button
                        size="small"
                        type="link"
                        onClick={() =>
                          archive.mutate({ id: w.id, restore: w.archived }, { onError: (e) => message.error(errorMessage(e, t)) })
                        }
                      >
                        {w.archived ? t('customers.restore') : t('assets.archive')}
                      </Button>
                    )}
                  </Flex>
                ),
              },
            ]
          : []),
      ]}
    />
  )

  return (
    <Flex vertical gap={16}>
      <Flex justify="space-between" align="center" wrap gap={8}>
        <Typography.Title level={3} style={{ margin: 0 }}>
          {t('stock.title')}
        </Typography.Title>
        <Flex gap={8}>
          {can.receipt && (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setReceipt({})}>
              {t('stock.receipt')}
            </Button>
          )}
          {can.inventory && <Button onClick={() => setInventory({})}>{t('stock.inventory')}</Button>}
          {canManage && <Button onClick={() => setEditing({})}>{t('stock.newWarehouse')}</Button>}
        </Flex>
      </Flex>
      <Typography.Text type="secondary">{t('stock.hint')}</Typography.Text>
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: 'balances', label: t('stock.balances'), children: <Flex vertical gap={12}>{filters}{balanceTable}</Flex> },
          { key: 'movements', label: t('stock.movements'), children: <Flex vertical gap={12}>{filters}{movementTable}</Flex> },
          {
            key: 'forecast',
            label: t('stock.forecast'),
            children: (
              <Flex vertical gap={12}>
                {filters}
                <ForecastTab
                  filter={{ warehouseId: filter.warehouseId, projectId: filter.projectId }}
                  canManage={canManage}
                  warehouses={activeWarehouses}
                  itemOptions={itemOptions}
                  label={warehouseLabel}
                />
              </Flex>
            ),
          },
          {
            key: 'transfers',
            label: t('stock.transfers'),
            children: <TransfersTab canManage={can.transfer} onNew={() => setTransfer({})} />,
          },
          {
            key: 'requests',
            label: t('stock.requests'),
            children: (
              <RequestsTab
                canManage={can.request}
                warehouses={activeWarehouses}
                itemOptions={itemOptions}
                label={warehouseLabel}
                onTransfer={(preset) => setTransfer(preset)}
                onReceipt={(preset) => setReceipt({ preset })}
              />
            ),
          },
          {
            key: 'serials',
            label: t('stock.serialsTab'),
            children: <SerialsTab canManage={can.serial} warehouses={activeWarehouses} itemOptions={itemOptions.filter((o) => o.serial)} label={warehouseLabel} />,
          },
          { key: 'fuel', label: t('fuel.tab'), children: <FuelTab canManage={canManage} /> },
          { key: 'warehouses', label: t('stock.warehouses'), children: warehouseTable },
        ]}
      />
      <ReceiptModal
        open={!!receipt}
        preset={receipt?.preset}
        onClose={() => setReceipt(null)}
        warehouses={activeWarehouses}
        itemOptions={itemOptions}
        ownerOptions={ownerOptions}
        label={warehouseLabel}
      />
      <TransferModal
        preset={transfer}
        onClose={() => setTransfer(null)}
        warehouses={activeWarehouses}
        itemOptions={itemOptions}
        ownerOptions={ownerOptions}
        label={warehouseLabel}
      />
      <InventoryModal
        target={inventory}
        onClose={() => setInventory(null)}
        warehouses={activeWarehouses}
        itemOptions={itemOptions}
        ownerOptions={ownerOptions}
        label={warehouseLabel}
      />
      <WarehouseModal target={editing} onClose={() => setEditing(null)} projects={(projects.data ?? []).filter((p) => p.status !== 'closed')} />
    </Flex>
  )
}

interface ReceiptForm {
  ownerCustomerId?: string
  warehouseId: string
  date: Dayjs
  document?: string
  comment?: string
  lines: { itemId?: string; quantity?: number; comment?: string; serials?: string[] }[]
}

/** Надходження за заявкою: склад, рядки (залишок до виконання) і заявка. */
export interface ReceiptPreset {
  warehouseId: string
  requestId: string
  requestNumber: number
  lines: { itemId: string; quantity: number }[]
}

function ReceiptModal({ open, preset, onClose, warehouses, itemOptions, ownerOptions, label }: {
  open: boolean
  preset?: ReceiptPreset
  ownerOptions: { value: string; label: string }[]
  onClose: () => void
  warehouses: Warehouse[]
  itemOptions: SerialItemOption[]
  label: (w: Warehouse) => string
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<ReceiptForm>()
  const receive = useReceive()
  const required = [{ required: true, message: t('validation.required') }]
  const [fileErrors, setFileErrors] = useState<Schemas['ReceiptFileError'][]>([])
  const [parsing, setParsing] = useState(false)
  // Екземпляр форми живе довше за вікно: при відкритті — чисті рядки, а не попереднє надходження
  useEffect(() => {
    if (open) form.resetFields()
  }, [open, form])
  const close = () => {
    setFileErrors([])
    onClose()
  }
  const fromFile = (file: File) => {
    setParsing(true)
    uploadFile<Schemas['ReceiptFileResult']>('/api/v1/stock/receipts/parse', file)
      .then((result) => {
        const filled = ((form.getFieldValue('lines') ?? []) as ReceiptForm['lines']).filter((x) => x?.itemId || x?.quantity != null)
        form.setFieldValue('lines', [
          ...filled,
          ...result.lines.map((x) => ({
            itemId: x.itemId,
            quantity: x.quantity,
            comment: x.comment ?? undefined,
            serials: x.serials.length > 0 ? x.serials : undefined,
          })),
        ])
        setFileErrors(result.errors)
        message.success(t('stock.fileLines', { count: result.lines.length }))
      })
      .catch((e: Error) => message.error(errorMessage(e, t)))
      .finally(() => setParsing(false))
  }
  const onFinish = (v: ReceiptForm) =>
    receive.mutate(
      {
        warehouseId: v.warehouseId,
        date: v.date.format(DATE),
        document: v.document,
        comment: v.comment,
        lines: (v.lines ?? [])
          .filter((x) => x.itemId && x.quantity != null)
          .map((x) => ({ itemId: x.itemId!, quantity: x.quantity!, comment: x.comment, serials: isSerial(itemOptions, x.itemId) ? x.serials : undefined })),
        requestId: preset?.requestId,
        ownerCustomerId: v.ownerCustomerId,
      },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          close()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  return (
    <Modal
      open={open}
      title={preset ? t('stock.receiptForRequest', { number: preset.requestNumber }) : t('stock.receipt')}
      width={760}
      destroyOnHidden
      onCancel={close}
      onOk={() => form.submit()}
      okText={t('common.save')}
      confirmLoading={receive.isPending}
    >
      <Form<ReceiptForm>
        form={form}
        name="stock-receipt"
        layout="vertical"
        onFinish={onFinish}
        requiredMark="optional"
        initialValues={{
          date: dayjs(),
          lines: preset ? preset.lines : [{}],
          warehouseId: preset?.warehouseId ?? warehouses.find((w) => w.central)?.id,
        }}
      >
        <Flex gap={12} wrap>
          <Form.Item name="warehouseId" label={t('stock.warehouse')} rules={required} style={{ minWidth: 260, flex: 1 }}>
            <Select showSearch={{ optionFilterProp: 'label' }} options={warehouses.map((w) => ({ value: w.id, label: label(w) }))} />
          </Form.Item>
          <Form.Item name="date" label={t('stock.date')} rules={required}>
            <DatePicker format="DD.MM.YYYY" allowClear={false} />
          </Form.Item>
          <Form.Item name="document" label={t('stock.documentNumber')}>
            <Input maxLength={100} style={{ width: 180 }} />
          </Form.Item>
          <Form.Item name="ownerCustomerId" label={t('stock.owner')} extra={t('stock.ownerHint')} style={{ minWidth: 220 }}>
            <Select allowClear showSearch={{ optionFilterProp: 'label' }} placeholder={t('stock.ownCompany')} options={ownerOptions} />
          </Form.Item>
        </Flex>
        <Flex gap={8} wrap style={{ marginBottom: 12 }}>
          <Button
            size="small"
            icon={<DownloadOutlined />}
            onClick={() =>
              void downloadFile('/api/v1/stock/receipts/template', {}, 'safetics-receipt.xlsx').catch((e: Error) =>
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
              fromFile(file)
              return false
            }}
          >
            <Button size="small" icon={<UploadOutlined />} loading={parsing} data-testid="receipt-file">
              {t('stock.fillFromFile')}
            </Button>
          </Upload>
        </Flex>
        {fileErrors.length > 0 && (
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 12 }}
            title={t('stock.fileErrors', { count: fileErrors.length })}
            description={
              <ul style={{ margin: 0, paddingInlineStart: 18 }} data-testid="receipt-file-errors">
                {fileErrors.map((e, i) => (
                  <li key={i}>
                    {t('import.rowN', { row: e.row })}:{' '}
                    {e.field === 'item' ? t('reports.item') : e.field === 'serials' ? t('stock.serials') : t('stock.quantity')} —{' '}
                    {t(`validation.${e.code}`, { defaultValue: e.code })}
                    {e.value ? ` («${e.value}»)` : ''}
                  </li>
                ))}
              </ul>
            }
          />
        )}
        <Form.List name="lines">
          {(fields, { add, remove }) => (
            <>
              {fields.map((field) => (
                <Flex key={field.key} vertical>
                  <Flex gap={8} align="start">
                    <Form.Item name={[field.name, 'itemId']} rules={required} style={{ marginBottom: 8, width: 280 }}>
                      <Select showSearch={{ optionFilterProp: 'label' }} placeholder={t('reports.item')} options={itemOptions} />
                    </Form.Item>
                    <Form.Item name={[field.name, 'quantity']} rules={required} style={{ marginBottom: 8 }}>
                      <InputNumber min={0} decimalSeparator="," placeholder={t('stock.quantity')} style={{ width: 140 }} />
                    </Form.Item>
                    <Form.Item name={[field.name, 'comment']} style={{ marginBottom: 8, flex: 1 }}>
                      <Input placeholder={t('reports.comment')} />
                    </Form.Item>
                    {fields.length > 1 && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
                  </Flex>
                  <Form.Item noStyle dependencies={[['lines', field.name, 'itemId']]}>
                    {() => {
                      const itemId = form.getFieldValue(['lines', field.name, 'itemId']) as string | undefined
                      return isSerial(itemOptions, itemId) ? <ReceiptSerials form={form} name={field.name} itemId={itemId!} /> : null
                    }}
                  </Form.Item>
                </Flex>
              ))}
              <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({})}>
                {t('stock.addLine')}
              </Button>
            </>
          )}
        </Form.List>
        <Form.Item name="comment" label={t('reports.comment')} style={{ marginTop: 12 }}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  )
}

interface InventoryTarget {
  warehouseId?: string
  itemId?: string
  current?: number
  ownerCustomerId?: string
}

interface InventoryForm {
  ownerCustomerId?: string
  warehouseId: string
  itemId: string
  date: Dayjs
  actualQuantity?: number
  reason: string
  presentSerials?: string[]
  newSerials?: string[]
}

function InventoryModal({ target, onClose, warehouses, itemOptions, ownerOptions, label }: {
  target: InventoryTarget | null
  ownerOptions: { value: string; label: string }[]
  onClose: () => void
  warehouses: Warehouse[]
  itemOptions: SerialItemOption[]
  label: (w: Warehouse) => string
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<InventoryForm>()
  const inventory = useInventory()
  useEffect(() => {
    if (target) form.resetFields()
  }, [target, form])
  const required = [{ required: true, message: t('validation.required') }]
  const watched = Form.useWatch([], form) as Partial<InventoryForm> | undefined
  const serial = isSerial(itemOptions, watched?.itemId)
  const onFinish = (v: InventoryForm) =>
    inventory.mutate(
      {
        warehouseId: v.warehouseId,
        itemId: v.itemId,
        date: v.date.format(DATE),
        actualQuantity: serial ? (v.presentSerials?.length ?? 0) + (v.newSerials?.length ?? 0) : (v.actualQuantity ?? 0),
        reason: v.reason,
        ownerCustomerId: v.ownerCustomerId,
        presentSerials: serial ? (v.presentSerials ?? []) : undefined,
        newSerials: serial ? v.newSerials : undefined,
      },
      {
        onSuccess: (r) => {
          message.success(r.difference === 0 ? t('stock.inventoryNoChange') : t('stock.inventoryDone', { difference: r.difference }))
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  return (
    <Modal
      open={!!target}
      title={t('stock.inventory')}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.save')}
      confirmLoading={inventory.isPending}
    >
      <Form<InventoryForm>
        form={form}
        name="stock-inventory"
        layout="vertical"
        onFinish={onFinish}
        requiredMark="optional"
        initialValues={{
          date: dayjs(),
          warehouseId: target?.warehouseId,
          itemId: target?.itemId,
          actualQuantity: target?.current,
          ownerCustomerId: target?.ownerCustomerId ?? undefined,
        }}
      >
        <Form.Item name="warehouseId" label={t('stock.warehouse')} rules={required}>
          <Select showSearch={{ optionFilterProp: 'label' }} options={warehouses.map((w) => ({ value: w.id, label: label(w) }))} />
        </Form.Item>
        <Form.Item name="itemId" label={t('reports.item')} rules={required}>
          <Select showSearch={{ optionFilterProp: 'label' }} options={itemOptions} />
        </Form.Item>
        <Form.Item name="ownerCustomerId" label={t('stock.owner')}>
          <Select allowClear showSearch={{ optionFilterProp: 'label' }} placeholder={t('stock.ownCompany')} options={ownerOptions} />
        </Form.Item>
        {serial && watched?.warehouseId && watched.itemId && (
          <InventorySerials form={form} warehouseId={watched.warehouseId} itemId={watched.itemId} ownerCustomerId={watched.ownerCustomerId} />
        )}
        <Flex gap={12}>
          {!serial && (
            <Form.Item name="actualQuantity" label={t('stock.actual')} rules={required} extra={target?.current != null ? t('stock.currentHint', { current: target.current }) : undefined}>
              <InputNumber min={0} decimalSeparator="," style={{ width: 160 }} />
            </Form.Item>
          )}
          <Form.Item name="date" label={t('stock.date')} rules={required}>
            <DatePicker format="DD.MM.YYYY" allowClear={false} />
          </Form.Item>
        </Flex>
        <Form.Item name="reason" label={t('stock.reason')} rules={required}>
          <Input />
        </Form.Item>
      </Form>
    </Modal>
  )
}

interface WarehouseForm {
  name: string
  projectId?: string
  assetId?: string
  isDefault?: boolean
}

function WarehouseModal({ target, onClose, projects }: {
  target: { warehouse?: Warehouse } | null
  onClose: () => void
  projects: { id: string; code: string }[]
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<WarehouseForm>()
  const save = useSaveWarehouse()
  useEffect(() => {
    if (target) form.resetFields()
  }, [target, form])
  const existing = target?.warehouse
  const projectId = Form.useWatch('projectId', form) as string | undefined
  const equipment = useProjectEquipment(existing?.projectId ?? projectId ?? '', !!target && !!(existing?.projectId ?? projectId))
  const assets = Array.from(new Map((equipment.data ?? []).map((a) => [a.assetId, a.assetCode])).entries())
  const required = [{ required: true, message: t('validation.required') }]
  const onFinish = (v: WarehouseForm) =>
    save.mutate(
      { id: existing?.id, body: { name: v.name, projectId: existing ? undefined : v.projectId, assetId: v.assetId, isDefault: v.isDefault } },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  return (
    <Modal
      open={!!target}
      title={existing ? existing.name : t('stock.newWarehouse')}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.save')}
      confirmLoading={save.isPending}
    >
      <Form<WarehouseForm>
        form={form}
        name="stock-warehouse"
        layout="vertical"
        onFinish={onFinish}
        requiredMark="optional"
        initialValues={existing ? { name: existing.name, assetId: existing.assetId, isDefault: existing.isDefault } : {}}
      >
        <Form.Item name="name" label={t('projects.name')} rules={required}>
          <Input maxLength={100} />
        </Form.Item>
        {!existing && (
          <Form.Item name="projectId" label={t('stock.project')} rules={required}>
            <Select
              showSearch={{ optionFilterProp: 'label' }}
              options={projects.map((p) => ({ value: p.id, label: p.code }))}
              onChange={() => form.setFieldValue('assetId', undefined)}
            />
          </Form.Item>
        )}
        <Form.Item name="assetId" label={t('stock.asset')} extra={t('stock.assetHint')}>
          <Select allowClear options={assets.map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="isDefault" label={t('stock.default')} valuePropName="checked" extra={t('stock.defaultHint')}>
          <Switch />
        </Form.Item>
      </Form>
    </Modal>
  )
}
