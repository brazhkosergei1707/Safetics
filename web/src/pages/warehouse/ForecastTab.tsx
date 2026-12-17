import { App, Button, Checkbox, Flex, Form, InputNumber, Modal, Select, Table, Tag, Tooltip, Typography } from 'antd'
import dayjs from 'dayjs'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { type ForecastRow, type Warehouse, useForecast, useSavePolicy } from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import { RequestModal } from './TransfersTab'

const STATUS_COLORS: Record<ForecastRow['status'], string> = { ok: 'green', warning: 'orange', critical: 'red' }
const num = (value: number) => Math.round(value * 100) / 100

/**
 * Прогноз днів запасу: середня витрата за добу, дні запасу, дата, коли закінчиться, статус за терміном поставки,
 * страховим запасом і мінімумом; «Налаштувати» (для складу або всієї компанії), «Заявка» з рекомендованою кількістю.
 */
export function ForecastTab({ filter, canManage, warehouses, itemOptions, label }: {
  filter: { warehouseId?: string; projectId?: string }
  canManage: boolean
  warehouses: Warehouse[]
  itemOptions: { value: string; label: string }[]
  label: (w: Warehouse) => string
}) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const [days, setDays] = useState(14)
  const forecast = useForecast({ ...filter, days })
  const [policy, setPolicy] = useState<ForecastRow>()
  const [request, setRequest] = useState<ForecastRow>()
  const unit = (r: ForecastRow) => r.unit

  return (
    <Flex vertical gap={12}>
      <Flex gap={8} align="center" wrap>
        <Typography.Text type="secondary">{t('stock.forecastWindow')}</Typography.Text>
        <Select
          value={days}
          onChange={setDays}
          style={{ width: 120 }}
          options={[7, 14, 30, 60].map((d) => ({ value: d, label: t('stock.daysN', { count: d }) }))}
        />
      </Flex>
      <Table<ForecastRow>
        rowKey={(r) => `${r.warehouseId}-${r.itemId}`}
        size="small"
        data-testid="stock-forecast"
        loading={forecast.isPending}
        dataSource={forecast.data ?? []}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        columns={[
          { title: t('stock.warehouse'), key: 'warehouse', render: (_, r) => (r.projectCode ? `${r.projectCode} · ${r.warehouseName}` : r.warehouseName) },
          { title: t('reports.item'), key: 'item', render: (_, r) => localized(r.itemName, lang) },
          { title: t('stock.onHand'), key: 'onHand', align: 'right', render: (_, r) => `${num(r.onHand)} ${unit(r)}` },
          { title: t('stock.inTransit'), key: 'transit', align: 'right', render: (_, r) => (r.inTransit ? `${num(r.inTransit)} ${unit(r)}` : '') },
          { title: t('stock.dailyUse'), key: 'daily', align: 'right', render: (_, r) => (r.dailyUse ? `${num(r.dailyUse)} ${unit(r)}` : '—') },
          {
            title: t('stock.daysLeft'),
            key: 'days',
            align: 'right',
            render: (_, r) =>
              r.daysLeft == null ? (
                '—'
              ) : (
                <Tooltip title={r.runOutOn ? t('stock.runOut', { date: dayjs(r.runOutOn).format('DD.MM.YYYY') }) : undefined}>
                  {num(r.daysLeft)}
                </Tooltip>
              ),
          },
          {
            title: t('stock.policy'),
            key: 'policy',
            render: (_, r) =>
              r.leadDays == null && r.minQuantity == null ? (
                <Typography.Text type="secondary">{t('stock.noPolicy')}</Typography.Text>
              ) : (
                <Typography.Text type="secondary">
                  {[
                    r.leadDays != null ? t('stock.leadShort', { days: r.leadDays }) : undefined,
                    r.safetyDays != null ? t('stock.safetyShort', { days: r.safetyDays }) : undefined,
                    r.minQuantity != null ? t('stock.minShort', { quantity: num(r.minQuantity), unit: r.unit }) : undefined,
                  ]
                    .filter(Boolean)
                    .join(' · ')}
                  {r.ownPolicy ? ` (${t('stock.ownPolicy')})` : ''}
                </Typography.Text>
              ),
          },
          {
            title: t('stock.status'),
            key: 'status',
            render: (_, r) => <Tag color={STATUS_COLORS[r.status]}>{t(`stock.forecastStatus.${r.status}`)}</Tag>,
          },
          {
            key: 'actions',
            align: 'right',
            render: (_, r) => (
              <Flex gap={4} justify="flex-end">
                {/* Заявка — лише на склад проєкту; центральний поповнюється надходженням */}
                {r.status !== 'ok' && !r.central && (
                  <Button size="small" type="primary" onClick={() => setRequest(r)}>
                    {r.recommended ? t('stock.requestN2', { quantity: num(r.recommended), unit: r.unit }) : t('stock.newRequest')}
                  </Button>
                )}
                {canManage && (
                  <Button size="small" type="link" onClick={() => setPolicy(r)}>
                    {t('stock.configure')}
                  </Button>
                )}
              </Flex>
            ),
          },
        ]}
      />
      <PolicyModal row={policy} onClose={() => setPolicy(undefined)} />
      <RequestModal
        open={!!request}
        preset={request ? { warehouseId: request.warehouseId, lines: [{ itemId: request.itemId, quantity: request.recommended ?? undefined }] } : undefined}
        onClose={() => setRequest(undefined)}
        warehouses={warehouses}
        itemOptions={itemOptions}
        label={label}
      />
    </Flex>
  )
}

interface PolicyForm {
  leadDays?: number
  safetyDays?: number
  minQuantity?: number
  warehouseOnly: boolean
}

function PolicyModal({ row, onClose }: { row?: ForecastRow; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<PolicyForm>()
  const save = useSavePolicy()
  useEffect(() => {
    if (row) form.resetFields()
  }, [row, form])
  if (!row) return null
  const onFinish = (v: PolicyForm) =>
    save.mutate(
      {
        warehouseId: v.warehouseOnly ? row.warehouseId : undefined,
        itemId: row.itemId,
        leadDays: v.leadDays ?? undefined,
        safetyDays: v.safetyDays ?? undefined,
        minQuantity: v.minQuantity ?? undefined,
      },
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
      open
      title={`${localized(row.itemName, i18n.language)} · ${row.warehouseName}`}
      destroyOnHidden
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.save')}
      confirmLoading={save.isPending}
    >
      <Form<PolicyForm>
        form={form}
        name="stock-policy"
        layout="vertical"
        onFinish={onFinish}
        initialValues={{
          leadDays: row.leadDays ?? undefined,
          safetyDays: row.safetyDays ?? undefined,
          minQuantity: row.minQuantity ?? undefined,
          warehouseOnly: row.ownPolicy,
        }}
      >
        <Typography.Paragraph type="secondary">{t('stock.policyHint')}</Typography.Paragraph>
        <Flex gap={12} wrap>
          <Form.Item name="leadDays" label={t('stock.leadDays')}>
            <InputNumber min={0} precision={0} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="safetyDays" label={t('stock.safetyDays')}>
            <InputNumber min={0} precision={0} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="minQuantity" label={t('stock.minQuantity')}>
            <InputNumber min={0} decimalSeparator="," suffix={row.unit} style={{ width: 160 }} />
          </Form.Item>
        </Flex>
        <Form.Item name="warehouseOnly" valuePropName="checked">
          <Checkbox>{t('stock.warehouseOnly')}</Checkbox>
        </Form.Item>
      </Form>
    </Modal>
  )
}
