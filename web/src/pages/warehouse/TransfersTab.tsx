import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { App, Button, Checkbox, DatePicker, Flex, Form, type FormInstance, Input, InputNumber, Modal, Popconfirm, Segmented, Select, Table, Tag, Typography } from 'antd'
import type { Dayjs } from 'dayjs'
import dayjs from 'dayjs'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import {
  type SupplyRequest,
  type Transfer,
  type Warehouse,
  useCancelTransfer,
  useCreateSupplyRequest,
  useRequestAssignees,
  useReceiveTransfer,
  useSendTransfer,
  useSupplyRequestAction,
  useSupplyRequests,
  useTransfers,
} from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import { TransferSerials } from './SerialFields'
import { type SerialItemOption, isSerial } from './serialItems'
import type { ReceiptPreset } from './WarehousePage'

const DATE = 'YYYY-MM-DD'
const num = (value: number) => Math.round(value * 1000) / 1000

const TRANSFER_COLORS: Record<Transfer['status'], string> = { sent: 'blue', received: 'green', cancelled: 'default' }
const REQUEST_COLORS: Record<SupplyRequest['status'], string> = {
  created: 'default',
  in_progress: 'blue',
  partial: 'orange',
  done: 'green',
  cancelled: 'default',
}

/** Переміщення з заявки: отримувач, рядки (залишок до виконання), заявка. */
export interface TransferPreset {
  toWarehouseId?: string
  requestId?: string
  requestNumber?: number
  lines?: { itemId: string; quantity: number }[]
}

type ItemOption = SerialItemOption

/** Переміщення: в дорозі / отримані / скасовані; «Отримати» з фактичною кількістю, «Скасувати» до отримання. */
export function TransfersTab({ canManage, onNew, projectId, receiveTo }: {
  canManage: boolean
  onNew: () => void
  /** Вкладка проєкту: лише переміщення складів проєкту */
  projectId?: string
  /** «Склад проєкту»: склади, на які можна отримати переміщення (без скасування й нових) */
  receiveTo?: string[]
}) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [status, setStatus] = useState<string>('sent')
  const transfers = useTransfers(status === 'all' ? undefined : status, projectId)
  const cancel = useCancelTransfer()
  const [receiving, setReceiving] = useState<Transfer>()

  return (
    <Flex vertical gap={12}>
      <Flex justify="space-between" wrap gap={8}>
        <Segmented
          value={status}
          onChange={(v) => setStatus(v as string)}
          options={[
            { value: 'sent', label: t('stock.transferStatus.sent') },
            { value: 'received', label: t('stock.transferStatus.received') },
            { value: 'cancelled', label: t('stock.transferStatus.cancelled') },
            { value: 'all', label: t('projects.all') },
          ]}
        />
        {canManage && (
          <Button icon={<PlusOutlined />} onClick={onNew} data-testid="transfer-new">
            {t('stock.newTransfer')}
          </Button>
        )}
      </Flex>
      <Table<Transfer>
        rowKey="id"
        size="small"
        data-testid="stock-transfers"
        loading={transfers.isPending}
        dataSource={transfers.data ?? []}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        columns={[
          { title: '№', dataIndex: 'number', width: 60 },
          { title: t('stock.route'), key: 'route', render: (_, x) => `${x.fromWarehouseName} → ${x.toWarehouseName}` },
          {
            title: t('stock.lines'),
            key: 'lines',
            render: (_, x) =>
              x.lines.map((l) => (
                <div key={l.itemId}>
                  {x.ownerName && <Tag color="purple">{x.ownerName}</Tag>}
                  {localized(l.itemName, lang)}: {num(l.quantity)} {l.unit}
                  {l.received != null && l.received !== l.quantity && (
                    <Typography.Text type="danger">
                      {' '}
                      → {num(l.received)} ({l.reason})
                    </Typography.Text>
                  )}
                  {l.serials.length > 0 && (
                    <Typography.Text type="secondary"> · {l.serials.map((x) => x.serialNo).join(', ')}</Typography.Text>
                  )}
                </div>
              )),
          },
          {
            title: t('stock.dates'),
            key: 'dates',
            width: 190,
            render: (_, x) => (
              <>
                {dayjs(x.sentOn).format('DD.MM.YYYY')}
                {x.receivedOn
                  ? ` → ${dayjs(x.receivedOn).format('DD.MM.YYYY')}`
                  : x.expectedOn
                    ? ` (${t('stock.expected')} ${dayjs(x.expectedOn).format('DD.MM')})`
                    : ''}
              </>
            ),
          },
          {
            title: t('stock.status'),
            key: 'status',
            width: 200,
            render: (_, x) => (
              <Flex gap={4} wrap>
                <Tag color={TRANSFER_COLORS[x.status]}>{t(`stock.transferStatus.${x.status}`)}</Tag>
                {x.requestNumber != null && <Tag>{t('stock.requestN', { number: x.requestNumber })}</Tag>}
                {x.discrepancyTaskNumber != null && <Tag color="red">{t('stock.discrepancyTask', { number: x.discrepancyTaskNumber })}</Tag>}
              </Flex>
            ),
          },
          ...(canManage || (receiveTo && receiveTo.length > 0)
            ? [
                {
                  key: 'actions',
                  align: 'right' as const,
                  render: (_: unknown, x: Transfer) =>
                    x.status === 'sent' && (
                      <Flex gap={4} justify="flex-end">
                        {(canManage || receiveTo?.includes(x.toWarehouseId)) && (
                          <Button size="small" type="primary" onClick={() => setReceiving(x)}>
                            {t('stock.receive')}
                          </Button>
                        )}
                        {canManage && (
                          <Popconfirm
                            title={t('stock.cancelTransferConfirm')}
                            onConfirm={() => cancel.mutate(x.id, { onError: (e) => message.error(errorMessage(e, t)) })}
                          >
                            <Button size="small">{t('common.cancel')}</Button>
                          </Popconfirm>
                        )}
                      </Flex>
                    ),
                },
              ]
            : []),
        ]}
      />
      <ReceiveModal transfer={receiving} onClose={() => setReceiving(undefined)} />
    </Flex>
  )
}

interface ReceiveForm {
  receivedOn: Dayjs
  lines: { itemId: string; received?: number; reason?: string; serials?: string[] }[]
}

function ReceiveModal({ transfer, onClose }: { transfer?: Transfer; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [form] = Form.useForm<ReceiveForm>()
  const receive = useReceiveTransfer()
  const values = Form.useWatch([], form) as ReceiveForm | undefined
  useEffect(() => {
    if (transfer) form.resetFields()
  }, [transfer, form])
  if (!transfer) return null
  const onFinish = (v: ReceiveForm) =>
    receive.mutate(
      {
        id: transfer.id,
        body: {
          receivedOn: v.receivedOn.format(DATE),
          lines: v.lines.map((l) => ({ itemId: l.itemId, received: l.received ?? 0, reason: l.reason, serials: l.serials })),
        },
      },
      {
        onSuccess: (r) => {
          message.success(r.discrepancyTaskId ? t('stock.receivedWithDiscrepancy') : t('stock.received'))
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  return (
    <Modal
      open
      title={t('stock.receiveTitle', { number: transfer.number })}
      width={720}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('stock.receive')}
      confirmLoading={receive.isPending}
    >
      <Form<ReceiveForm>
        form={form}
        name="stock-receive"
        layout="vertical"
        onFinish={onFinish}
        initialValues={{
          receivedOn: dayjs(),
          lines: transfer.lines.map((l) => ({
            itemId: l.itemId,
            received: l.quantity,
            serials: l.serials.length > 0 ? l.serials.filter((x) => x.status === 'in_transit').map((x) => x.id) : undefined,
          })),
        }}
      >
        <Typography.Paragraph type="secondary">
          {transfer.fromWarehouseName} → {transfer.toWarehouseName}
        </Typography.Paragraph>
        <Form.Item name="receivedOn" label={t('stock.receivedOn')} rules={[{ required: true, message: t('validation.required') }]}>
          <DatePicker format="DD.MM.YYYY" allowClear={false} />
        </Form.Item>
        {transfer.lines.map((line, i) => {
          const got = values?.lines?.[i]?.received
          const differs = got != null && got !== line.quantity
          return (
            <Flex key={line.itemId} gap={8} align="start" wrap>
              <Form.Item name={['lines', i, 'itemId']} hidden>
                <Input />
              </Form.Item>
              <Typography.Text style={{ width: 220, lineHeight: '32px' }}>
                {localized(line.itemName, lang)} ({t('stock.sentQuantity', { quantity: num(line.quantity), unit: line.unit })})
              </Typography.Text>
              <Form.Item name={['lines', i, 'received']} style={{ marginBottom: 8 }}>
                <InputNumber
                  min={0}
                  decimalSeparator=","
                  suffix={line.unit}
                  disabled={line.serials.length > 0}
                  style={{ width: 140 }}
                  placeholder={t('stock.receivedQuantity')}
                />
              </Form.Item>
              {line.serials.length > 0 && (
                <Form.Item name={['lines', i, 'serials']} style={{ marginBottom: 8, width: '100%' }} extra={t('stock.serialsReceivedHint')}>
                  <Checkbox.Group
                    data-testid="receive-serials"
                    options={line.serials.filter((x) => x.status === 'in_transit').map((x) => ({ value: x.id, label: x.serialNo }))}
                    onChange={(ids) => form.setFieldValue(['lines', i, 'received'], ids.length)}
                  />
                </Form.Item>
              )}
              {differs && (
                <Form.Item
                  name={['lines', i, 'reason']}
                  rules={[{ required: true, message: t('validation.required') }]}
                  style={{ marginBottom: 8, flex: 1, minWidth: 180 }}
                >
                  <Input placeholder={t('stock.discrepancyReason')} />
                </Form.Item>
              )}
            </Flex>
          )
        })}
      </Form>
    </Modal>
  )
}

interface TransferForm {
  ownerCustomerId?: string
  fromWarehouseId: string
  toWarehouseId: string
  sentOn: Dayjs
  expectedOn?: Dayjs
  comment?: string
  lines: { itemId?: string; quantity?: number; serials?: string[] }[]
}

/** Нове переміщення (з заявки — отримувач і рядки підставлені): на складі-відправнику одразу мінус. */
export function TransferModal({ preset, onClose, warehouses, itemOptions, ownerOptions, label }: {
  preset: TransferPreset | null
  ownerOptions: ItemOption[]
  onClose: () => void
  warehouses: Warehouse[]
  itemOptions: ItemOption[]
  label: (w: Warehouse) => string
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<TransferForm>()
  const send = useSendTransfer()
  useEffect(() => {
    if (preset) form.resetFields()
  }, [preset, form])
  const required = [{ required: true, message: t('validation.required') }]
  const options = warehouses.map((w) => ({ value: w.id, label: label(w) }))
  const onFinish = (v: TransferForm) =>
    send.mutate(
      {
        fromWarehouseId: v.fromWarehouseId,
        toWarehouseId: v.toWarehouseId,
        sentOn: v.sentOn.format(DATE),
        expectedOn: v.expectedOn?.format(DATE),
        comment: v.comment,
        requestId: preset?.requestId,
        ownerCustomerId: v.ownerCustomerId,
        lines: (v.lines ?? [])
          .filter((x) => x.itemId && x.quantity != null)
          .map((x) => ({ itemId: x.itemId!, quantity: x.quantity!, serials: isSerial(itemOptions, x.itemId) ? x.serials : undefined })),
      },
      {
        onSuccess: (r) => {
          message.success(t('stock.transferSent', { number: r.number }))
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  return (
    <Modal
      open={!!preset}
      title={preset?.requestNumber != null ? t('stock.transferForRequest', { number: preset.requestNumber }) : t('stock.newTransfer')}
      width={760}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('stock.send')}
      confirmLoading={send.isPending}
    >
      <Form<TransferForm>
        form={form}
        name="stock-transfer"
        layout="vertical"
        onFinish={onFinish}
        requiredMark="optional"
        initialValues={{
          sentOn: dayjs(),
          toWarehouseId: preset?.toWarehouseId,
          fromWarehouseId: warehouses.find((w) => w.central && w.id !== preset?.toWarehouseId)?.id,
          lines: preset?.lines ?? [{}],
        }}
      >
        <Flex gap={12} wrap>
          <Form.Item name="fromWarehouseId" label={t('stock.from')} rules={required} style={{ minWidth: 240, flex: 1 }}>
            <Select showSearch={{ optionFilterProp: 'label' }} options={options} />
          </Form.Item>
          <Form.Item name="toWarehouseId" label={t('stock.to')} rules={required} style={{ minWidth: 240, flex: 1 }}>
            <Select showSearch={{ optionFilterProp: 'label' }} options={options} />
          </Form.Item>
        </Flex>
        <Flex gap={12} wrap>
          <Form.Item name="sentOn" label={t('stock.sentOn')} rules={required}>
            <DatePicker format="DD.MM.YYYY" allowClear={false} />
          </Form.Item>
          <Form.Item name="expectedOn" label={t('stock.expectedOn')}>
            <DatePicker format="DD.MM.YYYY" />
          </Form.Item>
          <Form.Item name="ownerCustomerId" label={t('stock.owner')} style={{ minWidth: 200 }}>
            <Select allowClear showSearch={{ optionFilterProp: 'label' }} placeholder={t('stock.ownCompany')} options={ownerOptions} />
          </Form.Item>
          <Form.Item name="comment" label={t('reports.comment')} style={{ flex: 1, minWidth: 200 }}>
            <Input />
          </Form.Item>
        </Flex>
        <LineList itemOptions={itemOptions} serialForm={form} />
      </Form>
    </Modal>
  )
}

/**
 * Рядки «позиція — кількість» форми (переміщення, заявка). serialForm — переміщення: для серійної позиції —
 * вибір номерів зі складу відправника.
 */
function LineList({ itemOptions, serialForm }: { itemOptions: ItemOption[]; serialForm?: FormInstance }) {
  const { t } = useTranslation()
  const required = [{ required: true, message: t('validation.required') }]
  return (
    <Form.List name="lines">
      {(fields, { add, remove }) => (
        <>
          {fields.map((field) => (
            <Flex key={field.key} vertical>
              <Flex gap={8} align="start">
                <Form.Item name={[field.name, 'itemId']} rules={required} style={{ marginBottom: 8, width: 320 }}>
                  <Select showSearch={{ optionFilterProp: 'label' }} placeholder={t('reports.item')} options={itemOptions} />
                </Form.Item>
                <Form.Item name={[field.name, 'quantity']} rules={required} style={{ marginBottom: 8 }}>
                  <InputNumber min={0} decimalSeparator="," placeholder={t('stock.quantity')} style={{ width: 140 }} />
                </Form.Item>
                {fields.length > 1 && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
              </Flex>
              {serialForm && (
                <Form.Item
                  noStyle
                  dependencies={[['lines', field.name, 'itemId'], 'fromWarehouseId', 'ownerCustomerId']}
                >
                  {() => {
                    const itemId = serialForm.getFieldValue(['lines', field.name, 'itemId']) as string | undefined
                    return isSerial(itemOptions, itemId) ? (
                      <TransferSerials
                        form={serialForm}
                        name={field.name}
                        itemId={itemId!}
                        warehouseId={serialForm.getFieldValue('fromWarehouseId') as string | undefined}
                        ownerCustomerId={serialForm.getFieldValue('ownerCustomerId') as string | undefined}
                      />
                    ) : null
                  }}
                </Form.Item>
              )}
            </Flex>
          ))}
          <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({})}>
            {t('stock.addLine')}
          </Button>
        </>
      )}
    </Form.List>
  )
}

/** Заявки на постачання: створити, «В роботу», виконати переміщенням або надходженням, скасувати. */
export function RequestsTab({ canManage, warehouses, itemOptions, label, onTransfer, onReceipt, projectId }: {
  canManage: boolean
  /** Вкладка проєкту: лише заявки складів проєкту */
  projectId?: string
  warehouses: Warehouse[]
  itemOptions: ItemOption[]
  label: (w: Warehouse) => string
  onTransfer: (preset: TransferPreset) => void
  onReceipt: (preset: ReceiptPreset) => void
}) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [status, setStatus] = useState<string>('open')
  const requests = useSupplyRequests(status === 'all' ? undefined : status, projectId)
  const action = useSupplyRequestAction()
  const [creating, setCreating] = useState(false)
  const remaining = (r: SupplyRequest) =>
    r.lines.filter((l) => l.received < l.quantity).map((l) => ({ itemId: l.itemId, quantity: num(l.quantity - l.received) }))
  const run = (r: SupplyRequest, act: 'start' | 'cancel') =>
    action.mutate({ id: r.id, action: act }, { onError: (e) => message.error(errorMessage(e, t)) })

  return (
    <Flex vertical gap={12}>
      <Flex justify="space-between" wrap gap={8}>
        <Segmented
          value={status}
          onChange={(v) => setStatus(v as string)}
          options={[
            { value: 'open', label: t('stock.requestOpen') },
            { value: 'done', label: t('stock.requestStatus.done') },
            { value: 'cancelled', label: t('stock.requestStatus.cancelled') },
            { value: 'all', label: t('projects.all') },
          ]}
        />
        <Button icon={<PlusOutlined />} onClick={() => setCreating(true)} data-testid="request-new">
          {t('stock.newRequest')}
        </Button>
      </Flex>
      <Table<SupplyRequest>
        rowKey="id"
        size="small"
        data-testid="stock-requests"
        loading={requests.isPending}
        dataSource={requests.data ?? []}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        columns={[
          { title: '№', dataIndex: 'number', width: 60 },
          { title: t('stock.warehouse'), key: 'warehouse', render: (_, r) => (r.projectCode ? `${r.projectCode} · ${r.warehouseName}` : r.warehouseName) },
          {
            title: t('stock.lines'),
            key: 'lines',
            render: (_, r) =>
              r.lines.map((l) => (
                <div key={l.itemId}>
                  {localized(l.itemName, lang)}: {num(l.received)} / {num(l.quantity)} {l.unit}
                </div>
              )),
          },
          { title: t('stock.neededBy'), dataIndex: 'neededBy', width: 110, render: (d?: string) => (d ? dayjs(d).format('DD.MM.YYYY') : '') },
          {
            title: t('stock.requestAssignee'),
            key: 'assignee',
            render: (_, r) => (
              <Flex vertical>
                <span>{r.assigneeName ?? ''}</span>
                {r.taskNumber != null && (
                  <Typography.Text type="secondary" data-testid="request-task">
                    {t('stock.requestTask', { number: r.taskNumber })}
                  </Typography.Text>
                )}
              </Flex>
            ),
          },
          {
            title: t('stock.status'),
            key: 'status',
            width: 150,
            render: (_, r) => <Tag color={REQUEST_COLORS[r.status]}>{t(`stock.requestStatus.${r.status}`)}</Tag>,
          },
          { title: t('stock.author'), dataIndex: 'createdByName', width: 150 },
          ...(canManage
            ? [
                {
                  key: 'actions',
                  align: 'right' as const,
                  render: (_: unknown, r: SupplyRequest) =>
                    r.status !== 'done' &&
                    r.status !== 'cancelled' && (
                      <Flex gap={4} justify="flex-end" wrap>
                        {r.status === 'created' && (
                          <Button size="small" onClick={() => run(r, 'start')}>
                            {t('stock.startRequest')}
                          </Button>
                        )}
                        <Button
                          size="small"
                          onClick={() =>
                            onTransfer({ toWarehouseId: r.warehouseId, requestId: r.id, requestNumber: r.number, lines: remaining(r) })
                          }
                        >
                          {t('stock.byTransfer')}
                        </Button>
                        <Button
                          size="small"
                          onClick={() => onReceipt({ warehouseId: r.warehouseId, requestId: r.id, requestNumber: r.number, lines: remaining(r) })}
                        >
                          {t('stock.byReceipt')}
                        </Button>
                        <Popconfirm title={t('stock.cancelRequestConfirm')} onConfirm={() => run(r, 'cancel')}>
                          <Button size="small" danger>
                            {t('common.cancel')}
                          </Button>
                        </Popconfirm>
                      </Flex>
                    ),
                },
              ]
            : []),
        ]}
      />
      <RequestModal open={creating} onClose={() => setCreating(false)} warehouses={warehouses} itemOptions={itemOptions} label={label} />
    </Flex>
  )
}

interface RequestForm {
  warehouseId: string
  assigneeId?: string
  neededBy?: Dayjs
  comment?: string
  lines: { itemId?: string; quantity?: number }[]
}

/** Нова заявка; preset — склад і рядок (з прогнозу — рекомендована кількість). */
export function RequestModal({ open, preset, onClose, warehouses, itemOptions, label }: {
  open: boolean
  preset?: { warehouseId: string; lines: { itemId: string; quantity?: number }[] }
  onClose: () => void
  warehouses: Warehouse[]
  itemOptions: ItemOption[]
  label: (w: Warehouse) => string
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<RequestForm>()
  const create = useCreateSupplyRequest()
  useEffect(() => {
    if (open) form.resetFields()
  }, [open, form])
  // Відповідальний: за замовчуванням — комірник / менеджер проєкту складу
  const warehouseId = Form.useWatch('warehouseId', form) as string | undefined
  // Список — одразу при відкритті; склад лише визначає, кого запропонувати
  const assignees = useRequestAssignees(warehouseId, open)
  const preferred = assignees.data?.find((a) => a.preferred)?.id
  useEffect(() => {
    if (preferred && !form.getFieldValue('assigneeId')) form.setFieldValue('assigneeId', preferred)
  }, [preferred, form])
  const projectWarehouses = warehouses.filter((w) => !w.central)
  const onFinish = (v: RequestForm) =>
    create.mutate(
      {
        warehouseId: v.warehouseId,
        assigneeId: v.assigneeId,
        neededBy: v.neededBy?.format(DATE),
        comment: v.comment,
        lines: (v.lines ?? []).filter((x) => x.itemId && x.quantity != null).map((x) => ({ itemId: x.itemId!, quantity: x.quantity! })),
      },
      {
        onSuccess: (r) => {
          message.success(t('stock.requestCreated', { number: r.number }))
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  return (
    <Modal
      open={open}
      title={t('stock.newRequest')}
      width={720}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.save')}
      confirmLoading={create.isPending}
    >
      <Form<RequestForm>
        form={form}
        name="stock-request"
        layout="vertical"
        onFinish={onFinish}
        requiredMark="optional"
        initialValues={{ warehouseId: preset?.warehouseId, lines: preset?.lines ?? [{}] }}
      >
        <Flex gap={12} wrap>
          <Form.Item
            name="warehouseId"
            label={t('stock.requestWarehouse')}
            rules={[{ required: true, message: t('validation.required') }]}
            extra={t('stock.requestWarehouseHint')}
            style={{ minWidth: 260, flex: 1 }}
          >
            <Select
              showSearch={{ optionFilterProp: 'label' }}
              options={projectWarehouses.map((w) => ({ value: w.id, label: label(w) }))}
              onChange={() => form.setFieldValue('assigneeId', undefined)}
            />
          </Form.Item>
          <Form.Item
            name="assigneeId"
            label={t('stock.requestAssignee')}
            rules={[{ required: true, message: t('validation.required') }]}
            style={{ minWidth: 220, flex: 1 }}
          >
            <Select
              showSearch={{ optionFilterProp: 'label' }}
              loading={assignees.isFetching}
              options={(assignees.data ?? []).map((a) => ({ value: a.id, label: a.name }))}
            />
          </Form.Item>
          <Form.Item name="neededBy" label={t('stock.neededBy')}>
            <DatePicker format="DD.MM.YYYY" />
          </Form.Item>
        </Flex>
        <LineList itemOptions={itemOptions} />
        <Form.Item name="comment" label={t('reports.comment')} style={{ marginTop: 12 }}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  )
}
