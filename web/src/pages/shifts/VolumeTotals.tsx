import { Table } from 'antd'
import { useTranslation } from 'react-i18next'
import type { Schemas } from '../../api/client'
import { amount, unitLabel } from './volume'

type VolumeTotal = Schemas['VolumeTotal']

/** Обсяг × послуга в одиниці послуги, години рядків з обсягом і продуктивність (обсяг / год). */
export function VolumeTotals({ volumes }: { volumes: VolumeTotal[] }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  if (volumes.length === 0) return null
  return (
    <div data-testid="volume-totals">
      <Table<VolumeTotal>
        size="small"
        pagination={false}
        rowKey={(v) => `${v.serviceId}|${v.unit ?? ''}`}
        dataSource={volumes}
        style={{ marginTop: 12 }}
        columns={[
          { title: t('volume.service'), dataIndex: 'serviceCode' },
          {
            title: t('volume.amount'),
            align: 'right',
            render: (_, v) => `${amount(v.quantity, lang)} ${unitLabel(t, v.unit)}`,
          },
          {
            title: t('volume.hours'),
            align: 'right',
            render: (_, v) => (v.minutes > 0 ? amount(Math.round((v.minutes / 60) * 100) / 100, lang) : '—'),
          },
          {
            title: t('volume.productivity'),
            align: 'right',
            render: (_, v) =>
              v.productivity != null ? `${amount(v.productivity, lang)} ${t('volume.perHour', { unit: unitLabel(t, v.unit) })}` : '—',
          },
        ]}
      />
    </div>
  )
}
