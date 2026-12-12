import { DeleteOutlined, EditOutlined, PlusOutlined } from '@ant-design/icons'
import { Button, Divider, Flex, Table, Tag, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useItemTypes } from '../../api/items'
import { localized } from '../../i18n/localized'
import { ItemStatusTag } from './ItemDrawer'
import { ItemFormModal, type ItemFormValues } from './ItemFormModal'
import { type ReportItemEntry, nextKey } from './reportItems'
import { useFieldText } from './useFieldText'

interface Props {
  projectId: string
  value: ReportItemEntry[]
  onChange: (value: ReportItemEntry[]) => void
  editable: boolean
  people: { value: string; label: string }[]
  rows: { value: number; label: string }[]
  services: { value: string; label: string }[]
}

/** Розділ «Елементи» змінного рапорту. */
export function ReportItemsSection({ projectId, value, onChange, editable, people, rows, services }: Props) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const types = useItemTypes(true)
  const fieldText = useFieldText()
  const [editing, setEditing] = useState<{ mode: 'create' | 'status'; entry?: ReportItemEntry }>()
  const typeById = new Map((types.data ?? []).map((x) => [x.id, x]))
  const rowLabel = new Map(rows.map((r) => [r.value, r.label]))

  const onSubmit = (v: ItemFormValues) => {
    const old = editing?.entry
    const action = old?.action ?? (editing?.mode === 'status' ? 'status' : 'create')
    if (action === 'status' && !old && value.some((e) => e.itemId === v.itemId)) {
      setEditing(undefined)
      return
    }
    const entry: ReportItemEntry = {
      ...old,
      key: old?.key ?? nextKey(),
      action,
      itemId: old?.itemId ?? v.itemId,
      typeId: v.typeId,
      status: v.status,
      attributes: v.attributes ?? {},
      timeIndex: v.timeIndex,
      serviceId: v.serviceId,
      foundById: v.foundById,
      latitude: v.latitude,
      longitude: v.longitude,
    }
    onChange(old ? value.map((e) => (e.key === old.key ? entry : e)) : [...value, entry])
    setEditing(undefined)
  }

  const entry = editing?.entry
  const formValue: ItemFormValues | undefined = entry
    ? {
        itemId: entry.itemId,
        typeId: entry.typeId,
        status: entry.status,
        attributes: entry.attributes ?? {},
        timeIndex: entry.timeIndex,
        serviceId: entry.serviceId,
        foundById: entry.foundById,
        latitude: entry.latitude,
        longitude: entry.longitude,
      }
    : undefined
  const statusMode = editing?.mode === 'status' || entry?.action === 'status'

  return (
    <div data-testid="report-items">
      <Divider titlePlacement="start">{t('items.reportSection')}</Divider>
      <Typography.Paragraph type="secondary">{t('items.reportHint')}</Typography.Paragraph>
      {value.length > 0 && (
        <Table<ReportItemEntry>
          size="small"
          rowKey="key"
          pagination={false}
          dataSource={value}
          style={{ marginBottom: 8 }}
          columns={[
            { title: t('items.number'), render: (_, r) => r.number ?? <Tag>{t('items.created')}</Tag>, width: 90 },
            { title: t('items.type'), render: (_, r) => localized(typeById.get(r.typeId ?? '')?.name, lang) },
            {
              title: t('items.status'),
              render: (_, r) => {
                const type = typeById.get(r.typeId ?? '')
                return r.action === 'status' ? (
                  <Flex gap={4} align="center">
                    {r.statusFrom && <ItemStatusTag type={type} status={r.statusFrom} />}→
                    <ItemStatusTag type={type} status={r.status ?? ''} />
                  </Flex>
                ) : (
                  <ItemStatusTag type={type} status={r.status ?? type?.statuses[0]?.code ?? ''} />
                )
              },
            },
            {
              title: t('items.timeRow'),
              render: (_, r) => (r.timeIndex != null ? (rowLabel.get(r.timeIndex) ?? `#${r.timeIndex + 1}`) : '—'),
            },
            {
              title: t('items.fields'),
              render: (_, r) => {
                const type = typeById.get(r.typeId ?? '')
                return (type?.fields ?? [])
                  .filter((f) => r.attributes?.[f.key] != null && r.attributes?.[f.key] !== '')
                  .slice(0, 3)
                  .map((f) => `${localized(f.label, lang)}: ${fieldText(type, f.key, r.attributes![f.key])}`)
                  .join(' · ')
              },
            },
            {
              title: '',
              width: 90,
              render: (_, r) =>
                editable && (
                  <Flex gap={4}>
                    <Button size="small" icon={<EditOutlined />} onClick={() => setEditing({ mode: r.action, entry: r })} />
                    <Button
                      size="small"
                      icon={<DeleteOutlined />}
                      aria-label={t('items.remove')}
                      disabled={r.locked && r.action === 'create'}
                      onClick={() => onChange(value.filter((e) => e.key !== r.key))}
                    />
                  </Flex>
                ),
            },
          ]}
        />
      )}
      {editable && (
        <Flex gap={8}>
          <Button icon={<PlusOutlined />} onClick={() => setEditing({ mode: 'create' })}>
            {t('items.new')}
          </Button>
          <Button onClick={() => setEditing({ mode: 'status' })}>{t('items.changeExisting')}</Button>
        </Flex>
      )}
      <ItemFormModal
        open={!!editing}
        title={statusMode ? t('items.changeExisting') : t('items.new')}
        types={(types.data ?? []).filter((x) => !x.archived || x.id === entry?.typeId)}
        value={formValue}
        typeLocked={!!entry?.itemId}
        creationLocked={entry?.locked}
        people={statusMode ? undefined : people}
        rows={rows}
        services={statusMode ? undefined : services}
        pickFromProject={statusMode ? projectId : undefined}
        onSubmit={onSubmit}
        onCancel={() => setEditing(undefined)}
      />
    </div>
  )
}
