import { DownloadOutlined } from '@ant-design/icons'
import { App, Button, DatePicker, Dropdown, Flex, Table, Tabs, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { Project } from '../../api/projects'
import { useConsumableItems } from '../../api/reportCatalogs'
import {
  type Balance,
  type Movement,
  type SerialUnit,
  type Warehouse,
  downloadMovements,
  useBalances,
  useMovements,
  useSerials,
  useWarehouses,
} from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import { RequestsTab, TransfersTab } from './TransfersTab'
import type { SerialItemOption } from './serialItems'

const DATE = 'YYYY-MM-DD'
const amount = (value: number, lang: string) => value.toLocaleString(lang === 'uk' ? 'uk-UA' : 'en-GB', { maximumFractionDigits: 3 })

/**
 * Вкладка «Склад» проєкту («Склад проєкту» або «Склад: перегляд»): склади цього проєкту — залишки, рухи, заявки
 * (нова заявка), переміщення (отримати на склад проєкту), серійні одиниці на складах і обладнанні проєкту.
 */
export function ProjectStockTab({ project }: { project: Project }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const warehouses = useWarehouses(false, true, project.id)
  const items = useConsumableItems(false)
  const balances = useBalances({ projectId: project.id })
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>([dayjs().subtract(1, 'month').startOf('month'), dayjs()])
  const movementFilter = { projectId: project.id, from: range?.[0].format(DATE), to: range?.[1].format(DATE) }
  const movements = useMovements(movementFilter)
  const serials = useSerials({ projectId: project.id })
  const list = warehouses.data ?? []
  const label = (w: Pick<Warehouse, 'name'>) => w.name
  const itemOptions: SerialItemOption[] = (items.data ?? []).map((i) => ({
    value: i.id,
    label: `${localized(i.name, lang)} (${i.unit})`,
    serial: i.serialTracked,
  }))

  if (!warehouses.isPending && list.length === 0) {
    return <Typography.Text type="secondary">{t('stock.projectNoWarehouses')}</Typography.Text>
  }

  const kind = (m: Movement) => {
    const key: Record<string, string> = {
      receipt: 'receipt',
      inventory: 'inventory',
      transfer_in: 'transferIn',
      install: 'install',
      uninstall: 'uninstall',
      write_off: 'writeOff',
    }
    if (m.kind === 'transfer_out') return t(m.reversal ? 'stock.kinds.transferCancelled' : 'stock.kinds.transferOut')
    if (m.kind === 'report' || m.kind === 'task')
      return t(m.reversal ? `stock.kinds.${m.kind}Reversal` : `stock.kinds.${m.kind}`)
    return t(`stock.kinds.${key[m.kind] ?? m.kind}`)
  }

  return (
    <Tabs
      size="small"
      items={[
        {
          key: 'balances',
          label: t('stock.balances'),
          children: (
            <Table<Balance>
              rowKey={(r) => `${r.warehouseId}-${r.itemId}-${r.ownerCustomerId ?? ''}`}
              size="small"
              data-testid="project-stock-balances"
              loading={balances.isPending}
              dataSource={balances.data ?? []}
              pagination={{ pageSize: 50, hideOnSinglePage: true }}
              columns={[
                { title: t('stock.warehouse'), dataIndex: 'warehouseName' },
                { title: t('reports.item'), key: 'item', render: (_, r) => localized(r.itemName, lang) },
                { title: t('stock.owner'), key: 'owner', render: (_, r) => (r.ownerName ? <Tag color="purple">{r.ownerName}</Tag> : '') },
                { title: t('stock.onHand'), key: 'quantity', align: 'right', render: (_, r) => `${amount(r.quantity, lang)} ${r.unit}` },
                {
                  title: t('stock.inTransit'),
                  key: 'transit',
                  align: 'right',
                  render: (_, r) => (r.inTransit ? `${amount(r.inTransit, lang)} ${r.unit}` : ''),
                },
              ]}
            />
          ),
        },
        {
          key: 'movements',
          label: t('stock.movements'),
          children: (
            <Flex vertical gap={12}>
              <Flex gap={12} wrap>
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
                      void downloadMovements(movementFilter, key as 'csv' | 'xlsx').catch(() => message.error(t('errors.serverUnavailable'))),
                  }}
                >
                  <Button icon={<DownloadOutlined />}>{t('stock.export')}</Button>
                </Dropdown>
              </Flex>
              <Table<Movement>
                rowKey="id"
                size="small"
                loading={movements.isPending}
                dataSource={movements.data ?? []}
                pagination={{ pageSize: 50, hideOnSinglePage: true }}
                columns={[
                  { title: t('stock.date'), key: 'date', width: 110, render: (_, m) => dayjs(m.happenedOn).format('DD.MM.YYYY') },
                  { title: t('stock.movement'), key: 'kind', render: (_, m) => kind(m) },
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
                  { title: t('reports.comment'), dataIndex: 'comment' },
                ]}
              />
            </Flex>
          ),
        },
        {
          key: 'requests',
          label: t('stock.requests'),
          children: (
            <RequestsTab
              canManage={false}
              warehouses={list}
              itemOptions={itemOptions}
              label={label}
              projectId={project.id}
              onTransfer={() => undefined}
              onReceipt={() => undefined}
            />
          ),
        },
        {
          key: 'transfers',
          label: t('stock.transfers'),
          children: (
            <TransfersTab canManage={false} onNew={() => undefined} projectId={project.id} receiveTo={list.map((w) => w.id)} />
          ),
        },
        {
          key: 'serials',
          label: t('stock.serialsTab'),
          children: (
            <Table<SerialUnit>
              rowKey="id"
              size="small"
              loading={serials.isPending}
              dataSource={(serials.data ?? []).filter((u) => u.status !== 'written_off')}
              pagination={{ pageSize: 50, hideOnSinglePage: true }}
              columns={[
                { title: t('stock.serialNo'), dataIndex: 'serialNo' },
                { title: t('reports.item'), key: 'item', render: (_, u) => localized(u.itemName, lang) },
                { title: t('stock.status'), key: 'status', render: (_, u) => <Tag>{t(`stock.serialStatus.${u.status}`)}</Tag> },
                {
                  title: t('stock.serialPlace'),
                  key: 'place',
                  render: (_, u) => (u.status === 'installed' ? (u.assetCode ?? '') : (u.warehouseName ?? '')),
                },
              ]}
            />
          ),
        },
      ]}
    />
  )
}
