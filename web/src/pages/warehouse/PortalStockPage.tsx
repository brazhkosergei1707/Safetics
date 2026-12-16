import { DownloadOutlined } from '@ant-design/icons'
import { App, Button, Card, DatePicker, Dropdown, Flex, Table, Tag, Typography } from 'antd'
import type { Dayjs } from 'dayjs'
import dayjs from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { downloadFile } from '../../api/files'
import { type Balance, type Movement, usePortalBalances, usePortalMovements } from '../../api/warehouse'
import { localized } from '../../i18n/localized'

const DATE = 'YYYY-MM-DD'
const num = (value: number) => Math.round(value * 1000) / 1000

/** Портал замовника: залишки й рух його матеріалів (давальницьке) на складах підрядника, експорт. */
export function PortalStockPage() {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>([dayjs().subtract(1, 'month').startOf('month'), dayjs()])
  const from = range?.[0].format(DATE)
  const to = range?.[1].format(DATE)
  const balances = usePortalBalances()
  const movements = usePortalMovements(from, to)
  const kind = (m: Movement) => {
    if (m.kind === 'receipt') return <Tag color="green">{t('stock.kinds.receipt')}</Tag>
    if (m.kind === 'transfer_in' || m.kind === 'transfer_out') return <Tag color="blue">{t('stock.portalTransfer')}</Tag>
    if (m.kind === 'inventory') return <Tag color="purple">{t('stock.kinds.inventory')}</Tag>
    return <Tag color={m.reversal ? undefined : 'orange'}>{t(m.reversal ? 'stock.portalReversal' : 'stock.portalUse')}</Tag>
  }

  return (
    <Flex vertical gap={16}>
      <Typography.Title level={3} style={{ margin: 0 }}>
        {t('stock.portalTitle')}
      </Typography.Title>
      <Typography.Text type="secondary">{t('stock.portalHint')}</Typography.Text>
      <Card size="small" title={t('stock.balances')}>
        <Table<Balance>
          rowKey={(r) => `${r.warehouseId}-${r.itemId}`}
          size="small"
          data-testid="portal-balances"
          loading={balances.isPending}
          dataSource={balances.data ?? []}
          pagination={false}
          locale={{ emptyText: t('stock.noBalances') }}
          columns={[
            { title: t('stock.warehouse'), key: 'warehouse', render: (_, r) => (r.central ? t('stock.central') : `${r.projectCode ?? ''} · ${r.warehouseName}`) },
            { title: t('reports.item'), key: 'item', render: (_, r) => localized(r.itemName, lang) },
            { title: t('stock.quantity'), key: 'quantity', align: 'right', render: (_, r) => `${num(r.quantity)} ${r.unit}` },
            { title: t('stock.inTransit'), key: 'transit', align: 'right', render: (_, r) => (r.inTransit ? `${num(r.inTransit)} ${r.unit}` : '') },
          ]}
        />
      </Card>
      <Card
        size="small"
        title={t('stock.movements')}
        extra={
          <Flex gap={8}>
            <DatePicker.RangePicker
              format="DD.MM.YYYY"
              value={range}
              onChange={(value) => setRange(value && value[0] && value[1] ? [value[0], value[1]] : null)}
            />
            <Dropdown
              menu={{
                items: [
                  { key: 'xlsx', label: 'XLSX' },
                  { key: 'csv', label: 'CSV' },
                ],
                onClick: ({ key }) =>
                  void downloadFile('/api/v1/portal/stock/movements/export', { format: key, from, to }, `safetics-materials.${key}`).catch(
                    () => message.error(t('errors.serverUnavailable')),
                  ),
              }}
            >
              <Button icon={<DownloadOutlined />}>{t('stock.export')}</Button>
            </Dropdown>
          </Flex>
        }
      >
        <Table<Movement>
          rowKey="id"
          size="small"
          data-testid="portal-movements"
          loading={movements.isPending}
          dataSource={movements.data ?? []}
          pagination={{ pageSize: 50, hideOnSinglePage: true }}
          columns={[
            { title: t('stock.date'), dataIndex: 'happenedOn', width: 110, render: (d: string) => dayjs(d).format('DD.MM.YYYY') },
            { title: t('stock.movement'), key: 'kind', width: 170, render: (_, m) => kind(m) },
            { title: t('stock.warehouse'), dataIndex: 'warehouseName' },
            { title: t('reports.item'), key: 'item', render: (_, m) => localized(m.itemName, lang) },
            {
              title: t('stock.quantity'),
              key: 'quantity',
              align: 'right',
              render: (_, m) => `${m.quantity > 0 ? '+' : ''}${num(m.quantity)} ${m.unit}`,
            },
            { title: t('projects.code'), dataIndex: 'projectCode', width: 120 },
            { title: t('stock.document'), dataIndex: 'document' },
          ]}
        />
      </Card>
    </Flex>
  )
}
