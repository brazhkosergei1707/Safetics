import { DownloadOutlined, PlusOutlined } from '@ant-design/icons'
import { App, Button, Card, DatePicker, Dropdown, Flex, Form, InputNumber, Modal, Popconfirm, Segmented, Select, Table, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useAssetTypes, useAssets } from '../../api/assets'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { useProject, useProjects } from '../../api/projects'
import {
  type FuelFilter,
  type FuelNorm,
  type FuelRow,
  downloadFuel,
  useDeleteFuelNorm,
  useFuelNorms,
  useFuelReport,
  useSaveFuelNorm,
} from '../../api/warehouse'
import { localized } from '../../i18n/localized'
import { ShiftReportDrawer } from '../shifts/ShiftReportDrawer'

const DATE = 'YYYY-MM-DD'
const num = (value: number) => Math.round(value * 100) / 100

/**
 * Контроль палива: звіт «норма / факт» за поданими рапортами (мотогодини лічильників × норма проти списаного
 * палива), відхилення понад допуск, експорт; норми л/мотогодину на типі обладнання або одиниці (warehouse.manage).
 */
export function FuelTab({ canManage }: { canManage: boolean }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const projects = useProjects()
  const assets = useAssets({})
  const types = useAssetTypes()
  const norms = useFuelNorms()
  const removeNorm = useDeleteFuelNorm()
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>([dayjs().subtract(30, 'day'), dayjs()])
  const [projectId, setProjectId] = useState<string>()
  const [assetId, setAssetId] = useState<string>()
  const filter: FuelFilter = { from: range?.[0].format(DATE), to: range?.[1].format(DATE), projectId, assetId }
  const report = useFuelReport(filter)
  const [editing, setEditing] = useState<{ norm?: FuelNorm } | null>(null)
  const [opened, setOpened] = useState<FuelRow>()
  const openedProject = useProject(opened?.projectId)

  const rows = report.data ?? []
  const withNorm = rows.filter((r) => r.expected != null)
  const totalExpected = withNorm.reduce((sum, r) => sum + (r.expected ?? 0), 0)
  const totalFact = withNorm.reduce((sum, r) => sum + r.fact, 0)
  const assetOptions = (assets.data?.items ?? []).filter((a) => !a.archived).map((a) => ({ value: a.id, label: a.name ? `${a.code} · ${a.name}` : a.code }))
  const target = (n: FuelNorm) =>
    n.assetId
      ? n.assetName ? `${n.assetCode} · ${n.assetName}` : n.assetCode
      : t('fuel.typeLabel', { name: localized(n.assetTypeName ?? {}, lang) })

  return (
    <Flex vertical gap={12}>
      <Typography.Text type="secondary">{t('fuel.hint')}</Typography.Text>
      <Card size="small">
        <Flex gap={12} wrap align="center">
          <DatePicker.RangePicker
            format="DD.MM.YYYY"
            value={range}
            onChange={(value) => setRange(value && value[0] && value[1] ? [value[0], value[1]] : null)}
          />
          <Select
            allowClear
            showSearch={{ optionFilterProp: 'label' }}
            style={{ width: 180 }}
            placeholder={t('items.allProjects')}
            value={projectId}
            onChange={setProjectId}
            options={(projects.data ?? []).map((p) => ({ value: p.id, label: p.code }))}
          />
          <Select
            allowClear
            showSearch={{ optionFilterProp: 'label' }}
            style={{ width: 220 }}
            placeholder={t('fuel.allAssets')}
            value={assetId}
            onChange={setAssetId}
            options={assetOptions}
          />
          <Dropdown
            menu={{
              items: [
                { key: 'xlsx', label: 'XLSX' },
                { key: 'csv', label: 'CSV' },
              ],
              onClick: ({ key }) =>
                void downloadFuel(filter, key as 'csv' | 'xlsx').catch(() => message.error(t('errors.serverUnavailable'))),
            }}
          >
            <Button icon={<DownloadOutlined />}>{t('stock.export')}</Button>
          </Dropdown>
        </Flex>
      </Card>
      {withNorm.length > 0 && (
        <Typography.Text data-testid="fuel-totals">
          {t('fuel.totals', { expected: num(totalExpected), fact: num(totalFact), deviation: num(totalFact - totalExpected) })}
        </Typography.Text>
      )}
      <Table<FuelRow>
        rowKey="reportId"
        size="small"
        data-testid="fuel-report"
        loading={report.isPending}
        dataSource={rows}
        locale={{ emptyText: t('fuel.empty') }}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        onRow={(r) => ({ onClick: () => setOpened(r), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('fuel.date'), key: 'date', width: 110, render: (_, r) => dayjs(r.shiftDate).format('DD.MM.YYYY') },
          { title: t('fuel.shift'), dataIndex: 'shiftName', width: 110 },
          { title: t('stock.project'), dataIndex: 'projectCode', width: 110 },
          { title: t('fuel.equipment'), key: 'asset', render: (_, r) => (r.assetName ? `${r.assetCode} · ${r.assetName}` : r.assetCode) },
          { title: t('fuel.engineHours'), key: 'hours', align: 'right', render: (_, r) => (r.engineHours == null ? '—' : num(r.engineHours)) },
          {
            title: t('fuel.expected'),
            key: 'expected',
            align: 'right',
            render: (_, r) => (r.expected == null ? <Typography.Text type="secondary">{t('fuel.noNorm')}</Typography.Text> : num(r.expected)),
          },
          { title: t('fuel.fact'), key: 'fact', align: 'right', render: (_, r) => num(r.fact) },
          {
            title: t('fuel.deviation'),
            key: 'deviation',
            align: 'right',
            render: (_, r) =>
              r.deviation == null ? (
                ''
              ) : (
                <Flex gap={6} justify="flex-end" align="center">
                  <span>
                    {r.deviation > 0 ? '+' : ''}
                    {num(r.deviation)}
                    {r.deviationPct != null && ` (${r.deviationPct > 0 ? '+' : ''}${num(r.deviationPct)} %)`}
                  </span>
                  {r.exceeded && <Tag color="red">{t('fuel.exceeded')}</Tag>}
                </Flex>
              ),
          },
        ]}
      />

      <Flex justify="space-between" align="center">
        <Typography.Title level={5} style={{ margin: 0 }}>
          {t('fuel.norms')}
        </Typography.Title>
        {canManage && (
          <Button icon={<PlusOutlined />} onClick={() => setEditing({})}>
            {t('fuel.newNorm')}
          </Button>
        )}
      </Flex>
      <Table<FuelNorm>
        rowKey="id"
        size="small"
        data-testid="fuel-norms"
        loading={norms.isPending}
        dataSource={norms.data ?? []}
        pagination={false}
        columns={[
          { title: t('fuel.target'), key: 'target', render: (_, n) => target(n) },
          { title: t('fuel.litersPerHour'), key: 'norm', align: 'right', render: (_, n) => num(n.litersPerHour) },
          { title: t('fuel.tolerance'), key: 'tolerance', align: 'right', render: (_, n) => num(n.tolerancePct) },
          ...(canManage
            ? [
                {
                  key: 'actions',
                  align: 'right' as const,
                  render: (_: unknown, n: FuelNorm) => (
                    <Flex gap={4} justify="flex-end">
                      <Button size="small" type="link" onClick={() => setEditing({ norm: n })}>
                        {t('common.edit')}
                      </Button>
                      <Popconfirm title={t('fuel.deleteNorm')} onConfirm={() => removeNorm.mutate(n.id)}>
                        <Button size="small" type="link" danger>
                          {t('common.delete')}
                        </Button>
                      </Popconfirm>
                    </Flex>
                  ),
                },
              ]
            : []),
        ]}
      />
      {editing && (
        <NormModal
          norm={editing.norm}
          typeOptions={(types.data ?? []).filter((x) => !x.archived).map((x) => ({ value: x.id, label: localized(x.name, lang) }))}
          assetOptions={assetOptions}
          onClose={() => setEditing(null)}
        />
      )}
      {opened && openedProject.data && (
        <ShiftReportDrawer project={openedProject.data} shiftId={opened.shiftId} onClose={() => setOpened(undefined)} />
      )}
    </Flex>
  )
}

interface NormForm {
  kind: 'type' | 'asset'
  assetTypeId?: string
  assetId?: string
  litersPerHour: number
  tolerancePct?: number | null
}

function NormModal({ norm, typeOptions, assetOptions, onClose }: {
  norm?: FuelNorm
  typeOptions: { value: string; label: string }[]
  assetOptions: { value: string; label: string }[]
  onClose: () => void
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<NormForm>()
  const save = useSaveFuelNorm()
  const kind = Form.useWatch('kind', form)

  const submit = (values: NormForm) =>
    save.mutate(
      {
        assetTypeId: values.kind === 'type' ? values.assetTypeId : undefined,
        assetId: values.kind === 'asset' ? values.assetId : undefined,
        litersPerHour: values.litersPerHour,
        tolerancePct: values.tolerancePct ?? undefined,
      },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          onClose()
        },
        onError: (e) => {
          if (!applyFieldErrors(form, e, t)) message.error(errorMessage(e, t))
        },
      },
    )

  return (
    <Modal
      open
      title={t('fuel.newNorm')}
      destroyOnHidden
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      onOk={() => form.submit()}
      confirmLoading={save.isPending}
      onCancel={onClose}
    >
      <Form<NormForm>
        form={form}
        name="fuel-norm"
        layout="vertical"
        onFinish={submit}
        requiredMark="optional"
        initialValues={
          norm
            ? {
                kind: norm.assetId ? 'asset' : 'type',
                assetTypeId: norm.assetTypeId ?? undefined,
                assetId: norm.assetId ?? undefined,
                litersPerHour: norm.litersPerHour,
                tolerancePct: norm.tolerancePct,
              }
            : { kind: 'type' }
        }
      >
        <Form.Item name="kind">
          <Segmented
            disabled={!!norm}
            options={[
              { value: 'type', label: t('fuel.targetType') },
              { value: 'asset', label: t('fuel.targetAsset') },
            ]}
          />
        </Form.Item>
        {kind === 'asset' ? (
          <Form.Item name="assetId" label={t('fuel.targetAsset')} rules={[{ required: true, message: t('validation.required') }]}>
            <Select data-testid="fuel-norm-asset" disabled={!!norm} showSearch={{ optionFilterProp: 'label' }} options={assetOptions} />
          </Form.Item>
        ) : (
          <Form.Item name="assetTypeId" label={t('fuel.targetType')} rules={[{ required: true, message: t('validation.required') }]}>
            <Select data-testid="fuel-norm-type" disabled={!!norm} showSearch={{ optionFilterProp: 'label' }} options={typeOptions} />
          </Form.Item>
        )}
        <Flex gap={12}>
          <Form.Item name="litersPerHour" label={t('fuel.litersPerHour')} rules={[{ required: true, message: t('validation.required') }]}>
            <InputNumber data-testid="fuel-norm-value" min={0.01} step={0.5} style={{ width: 160 }} />
          </Form.Item>
          <Form.Item name="tolerancePct" label={t('fuel.tolerance')} extra={t('fuel.toleranceHint')}>
            <InputNumber min={0} max={100} style={{ width: 120 }} />
          </Form.Item>
        </Flex>
      </Form>
    </Modal>
  )
}
