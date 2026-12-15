import { DownloadOutlined } from '@ant-design/icons'
import { App, Button, Card, DatePicker, Descriptions, Dropdown, Flex, Select, Space, Switch, Table, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { useCustomers } from '../../api/customers'
import { useProjects } from '../../api/projects'
import { downloadServiceTypes, type ServiceTypeFilter, type ServiceTypeRow, useServiceTypeReport } from '../../api/reports'
import { localized } from '../../i18n/localized'
import { amount, unitLabel } from '../shifts/volume'

const DATE = 'YYYY-MM-DD'

/**
 * Розріз «Типи послуг»: рядок — тип послуги (або замовник × тип), обсяг в одиниці типу (замовлення —
 * завершені в періоді, год — години), інші обсяги окремо, години, продуктивність, послуги. Експорт
 * зведення й одного типу — CSV / XLSX.
 */
export function ServiceTypeReport() {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const { data: session } = useSession()
  const portal = !hasPermission(session, 'task.view')
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().subtract(5, 'month').startOf('month'), dayjs()])
  const [projectId, setProjectId] = useState<string>()
  const [customerId, setCustomerId] = useState<string>()
  const [byCustomer, setByCustomer] = useState(false)
  const [includeDrafts, setIncludeDrafts] = useState(false)
  const projects = useProjects()
  const customers = useCustomers({}, hasPermission(session, 'client.view'))
  const filter: ServiceTypeFilter = {
    from: range[0].format(DATE),
    to: range[1].format(DATE),
    projectId,
    customerId,
    byCustomer,
    includeDrafts,
  }
  const report = useServiceTypeReport(filter)

  const hours = (minutes: number) => amount(Math.round((minutes / 60) * 10) / 10, lang)
  const volumeText = (r: ServiceTypeRow) =>
    r.volume == null ? '—' : `${amount(r.volume, lang)} ${unitLabel(t, r.unit)}`
  const productivityText = (r: ServiceTypeRow) => {
    if (r.productivity == null) return '—'
    if (r.unit === 'order') return `${amount(r.productivity, lang)} ${t('serviceTypeReport.hoursPerOrder')}`
    return `${amount(r.productivity, lang)} ${t('volume.perHour', { unit: unitLabel(t, r.unit) })}`
  }
  const download = (format: 'csv' | 'xlsx', typeId?: string) =>
    downloadServiceTypes(filter, format, typeId).catch(() => message.error(t('errors.serverUnavailable')))
  const exportMenu = (typeId?: string) => ({
    items: [
      { key: 'xlsx', label: 'XLSX' },
      { key: 'csv', label: 'CSV' },
    ],
    onClick: ({ key }: { key: string }) => void download(key as 'csv' | 'xlsx', typeId),
  })

  const details = (r: ServiceTypeRow) => (
    <Descriptions
      size="small"
      column={1}
      items={[
        {
          label: t('summary.byCode'),
          children: (
            <Flex gap={4} wrap>
              {r.codes.map((c) => (
                <Tag key={c.code} color={c.billable ? 'green' : undefined}>
                  {c.code}: {hours(c.minutes)} {t('projects.hoursShort')}
                </Tag>
              ))}
            </Flex>
          ),
        },
        ...(r.breakdown.length > 0
          ? [
              {
                label: t('volume.breakdown'),
                children: (
                  <Flex vertical gap={2}>
                    {r.breakdown.map((b, i) => (
                      <span key={i}>
                        {[b.activityCode, ...Object.values(b.fields)].filter(Boolean).join(' · ')}: {amount(b.quantity, lang)}{' '}
                        {unitLabel(t, b.unit)}
                      </span>
                    ))}
                  </Flex>
                ),
              },
            ]
          : []),
      ]}
    />
  )

  const columns = [
    ...(byCustomer
      ? [{ title: t('projects.customer'), key: 'customer', render: (_: unknown, r: ServiceTypeRow) => r.customerName ?? '—' }]
      : []),
    {
      title: t('serviceTypeReport.type'),
      key: 'type',
      render: (_: unknown, r: ServiceTypeRow) => (
        <Typography.Text strong>{localized(r.serviceTypeName, lang)}</Typography.Text>
      ),
    },
    { title: t('serviceTypeReport.volume'), key: 'volume', align: 'right' as const, render: (_: unknown, r: ServiceTypeRow) => volumeText(r) },
    {
      title: t('serviceTypeReport.otherVolumes'),
      key: 'other',
      render: (_: unknown, r: ServiceTypeRow) => (
        <Flex gap={4} wrap>
          {r.otherVolumes.map((v) => (
            <Tag key={v.unit}>
              {amount(v.quantity, lang)} {unitLabel(t, v.unit)}
            </Tag>
          ))}
        </Flex>
      ),
    },
    { title: t('summary.billable'), key: 'billable', align: 'right' as const, render: (_: unknown, r: ServiceTypeRow) => hours(r.billableMinutes) },
    ...(portal
      ? []
      : [{ title: t('summary.nonBillable'), key: 'nonBillable', align: 'right' as const, render: (_: unknown, r: ServiceTypeRow) => hours(r.nonBillableMinutes) }]),
    { title: t('serviceTypeReport.productivity'), key: 'productivity', render: (_: unknown, r: ServiceTypeRow) => productivityText(r) },
    {
      title: t('serviceTypeReport.services'),
      key: 'services',
      render: (_: unknown, r: ServiceTypeRow) => t('serviceTypeReport.servicesValue', { worked: r.servicesWorked, completed: r.servicesCompleted }),
    },
    {
      title: '',
      key: 'export',
      render: (_: unknown, r: ServiceTypeRow) => (
        <Dropdown menu={exportMenu(r.serviceTypeId)}>
          <Button size="small" type="link" icon={<DownloadOutlined />} data-testid={`export-type-${r.serviceTypeCode}`}>
            {t('serviceTypeReport.exportType')}
          </Button>
        </Dropdown>
      ),
    },
  ]

  return (
    <Flex vertical gap={16}>
      <Card size="small">
        <Flex gap={12} wrap align="center">
          <DatePicker.RangePicker
            value={range}
            format="DD.MM.YYYY"
            allowClear={false}
            onChange={(v) => v?.[0] && v[1] && setRange([v[0], v[1]])}
          />
          <Select
            allowClear
            style={{ width: 220 }}
            placeholder={t('summary.allProjects')}
            value={projectId}
            onChange={setProjectId}
            showSearch={{ optionFilterProp: 'label' }}
            options={(projects.data ?? []).map((p) => ({ value: p.id, label: `${p.code} · ${p.name}` }))}
          />
          {!portal && hasPermission(session, 'client.view') && (
            <Select
              allowClear
              style={{ width: 220 }}
              placeholder={t('serviceTypeReport.allCustomers')}
              value={customerId}
              onChange={setCustomerId}
              showSearch={{ optionFilterProp: 'label' }}
              options={(customers.data ?? []).map((c) => ({ value: c.id, label: c.name }))}
            />
          )}
          <Space>
            <Switch checked={byCustomer} onChange={setByCustomer} data-testid="service-types-by-customer" />
            {t('serviceTypeReport.byCustomer')}
          </Space>
          {!portal && (
            <Space>
              <Switch checked={includeDrafts} onChange={setIncludeDrafts} />
              {t('summary.includeDrafts')}
            </Space>
          )}
          <Dropdown menu={exportMenu()} disabled={!report.data?.rows.length}>
            <Button icon={<DownloadOutlined />} data-testid="export-service-types">
              {t('serviceTypeReport.exportSummary')}
            </Button>
          </Dropdown>
        </Flex>
      </Card>
      <Typography.Text type="secondary">{t('serviceTypeReport.hint')}</Typography.Text>
      <Table<ServiceTypeRow>
        rowKey={(r) => `${r.customerId ?? ''}|${r.serviceTypeId}`}
        size="small"
        bordered
        loading={report.isFetching}
        dataSource={report.data?.rows ?? []}
        columns={columns}
        pagination={false}
        scroll={{ x: 'max-content' }}
        expandable={{ expandedRowRender: details }}
        data-testid="service-types-table"
      />
    </Flex>
  )
}
