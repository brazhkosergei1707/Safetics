import { DownloadOutlined } from '@ant-design/icons'
import { App, Button, Card, DatePicker, Dropdown, Flex, Select, Table, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { type ResourceFilter, type SerialResource, downloadResource, useResourceReport } from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import type { SerialItemOption } from './serialItems'

const DATE = 'YYYY-MM-DD'
const num = (value: number) => Math.round(value * 10) / 10
const day = (d?: string | null) => (d ? dayjs(d).format('DD.MM.YYYY') : '')

/**
 * Ресурс серійних одиниць: встановлені зараз і списані за період — зміни й метри, поки стояли на обладнанні;
 * середні за позицією (по списаних), експорт.
 */
export function ResourceView({ itemOptions }: { itemOptions: SerialItemOption[] }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [itemId, setItemId] = useState<string>()
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>([dayjs().subtract(90, 'day'), dayjs()])
  const filter: ResourceFilter = { itemId, from: range?.[0].format(DATE), to: range?.[1].format(DATE) }
  const report = useResourceReport(filter)
  const rows = report.data ?? []
  const summary = Object.values(
    rows
      .filter((r) => r.status === 'written_off')
      .reduce<Record<string, { name: string; count: number; metres: number; shifts: number }>>((acc, r) => {
        const s = (acc[r.itemId] ??= { name: localized(r.itemName, lang), count: 0, metres: 0, shifts: 0 })
        s.count += 1
        s.metres += r.metres
        s.shifts += r.shifts
        return acc
      }, {}),
  )

  return (
    <Flex vertical gap={12}>
      <Card size="small">
        <Flex gap={12} wrap align="center">
          <DatePicker.RangePicker
            format="DD.MM.YYYY"
            value={range}
            onChange={(value) => setRange(value && value[0] && value[1] ? [value[0], value[1]] : null)}
          />
          <Select allowClear style={{ width: 220 }} placeholder={t('stock.allItems')} value={itemId} onChange={setItemId} options={itemOptions} />
          <Dropdown
            menu={{
              items: [
                { key: 'xlsx', label: 'XLSX' },
                { key: 'csv', label: 'CSV' },
              ],
              onClick: ({ key }) =>
                void downloadResource(filter, key as 'csv' | 'xlsx').catch(() => message.error(t('errors.serverUnavailable'))),
            }}
          >
            <Button icon={<DownloadOutlined />}>{t('stock.export')}</Button>
          </Dropdown>
        </Flex>
      </Card>
      <Typography.Text type="secondary">{t('stock.resourceHint')}</Typography.Text>
      {summary.length > 0 && (
        <Flex vertical data-testid="resource-summary">
          {summary.map((s) => (
            <Typography.Text key={s.name}>
              {t('stock.resourceAverage', { name: s.name, count: s.count, metres: num(s.metres / s.count), shifts: num(s.shifts / s.count) })}
            </Typography.Text>
          ))}
        </Flex>
      )}
      <Table<SerialResource>
        rowKey="unitId"
        size="small"
        data-testid="serial-resource"
        loading={report.isPending}
        dataSource={rows}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        columns={[
          { title: t('stock.serialNo'), dataIndex: 'serialNo' },
          { title: t('reports.item'), key: 'item', render: (_, r) => localized(r.itemName, lang) },
          {
            title: t('stock.status'),
            key: 'status',
            render: (_, r) => <Tag>{t(`stock.serialStatus.${r.status}`, { defaultValue: r.status })}</Tag>,
          },
          { title: t('stock.serialAsset'), dataIndex: 'assetCode' },
          { title: t('stock.resourceInstalled'), key: 'installed', render: (_, r) => day(r.firstInstalledOn) },
          { title: t('stock.serialStatus.written_off'), key: 'off', render: (_, r) => day(r.writtenOffOn) },
          { title: t('stock.resourceShifts'), dataIndex: 'shifts', align: 'right' },
          { title: t('stock.resourceMetres'), key: 'metres', align: 'right', render: (_, r) => num(r.metres) },
        ]}
      />
    </Flex>
  )
}
