import { App, Button, Descriptions, Divider, Drawer, Empty, Flex, Tag, Timeline, Typography } from 'antd'
import dayjs from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { errorMessage } from '../../api/formErrors'
import { type Item, type ItemType, useItem, useItemTypes, useUpdateItem } from '../../api/items'
import { localized } from '../../i18n/localized'
import { ItemFormModal, type ItemFormValues } from './ItemFormModal'
import { useFieldText } from './useFieldText'

/** Мітка статусу елемента з кольором типу. */
export function ItemStatusTag({ type, status }: { type?: ItemType; status: string }) {
  const { i18n } = useTranslation()
  const def = type?.statuses.find((s) => s.code === status)
  return (
    <Tag color={def?.color && def.color !== 'default' ? def.color : undefined}>
      {def ? localized(def.label, i18n.language) : status}
    </Tag>
  )
}

/** Картка елемента: дані, поля, історія, рапорти; зміна — менеджер і супервайзер проєкту. */
export function ItemDrawer({ id, onClose }: { id?: string; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const detail = useItem(id)
  const types = useItemTypes(true)
  const update = useUpdateItem()
  const fieldText = useFieldText()
  const [editing, setEditing] = useState(false)
  const item: Item | undefined = detail.data?.item
  const type = (types.data ?? []).find((x) => x.id === item?.typeId)
  const fmt = (v?: string | null) => (v ? dayjs(v).format('DD.MM.YYYY HH:mm') : '—')

  const onSubmit = (values: ItemFormValues) => {
    if (!item) return
    update.mutate(
      {
        id: item.id,
        body: {
          status: values.status ?? item.status,
          attributes: Object.fromEntries(
            Object.entries(values.attributes ?? {}).filter(([, v]) => v !== undefined && v !== null && v !== ''),
          ),
          foundById: item.foundById ?? undefined,
          latitude: values.latitude ?? undefined,
          longitude: values.longitude ?? undefined,
          version: item.version,
        },
      },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          setEditing(false)
        },
        onError: (e) => message.error(errorMessage(e, t)),
      },
    )
  }

  return (
    <Drawer
      open={!!id}
      onClose={onClose}
      size={640}
      destroyOnHidden
      title={item ? `${item.number} · ${localized(item.typeName, lang)}` : t('items.title')}
      extra={
        item?.canEdit && (
          <Button type="primary" onClick={() => setEditing(true)}>
            {t('items.edit')}
          </Button>
        )
      }
    >
      {item && (
        <div data-testid="item-card">
          <Flex gap={8} style={{ marginBottom: 12 }}>
            <ItemStatusTag type={type} status={item.status} />
            {item.locked && <Tag>{t('items.locked')}</Tag>}
          </Flex>
          <Descriptions
            size="small"
            column={1}
            items={[
              { label: t('items.project'), children: item.projectCode },
              { label: t('items.service'), children: item.serviceCode ?? '—' },
              { label: t('items.foundAt'), children: fmt(item.foundAt) },
              { label: t('items.foundBy'), children: item.foundByName ?? '—' },
              { label: t('items.equipment'), children: item.assetCode ?? '—' },
              {
                label: t('items.coordinates'),
                children: item.latitude != null ? `${item.latitude}, ${item.longitude}` : '—',
              },
              {
                label: t('items.source'),
                children: [
                  t(`items.sources.${item.source}`),
                  item.shiftDate ? dayjs(item.shiftDate).format('DD.MM.YYYY') : '',
                  item.taskNumber ? `#${item.taskNumber}` : '',
                ]
                  .filter(Boolean)
                  .join(' · '),
              },
              ...(type?.fields ?? []).map((f) => ({
                label: localized(f.label, lang),
                children: fieldText(type, f.key, item.attributes[f.key]),
              })),
            ]}
          />
          <Divider titlePlacement="start">{t('items.reports')}</Divider>
          {(detail.data?.reports ?? []).length === 0 ? (
            <Typography.Text type="secondary">—</Typography.Text>
          ) : (
            <Flex vertical gap={4}>
              {detail.data!.reports.map((r) => (
                <Typography.Text key={`${r.shiftId}-${r.action}`}>
                  {r.assetCode} · {dayjs(r.date).format('DD.MM.YYYY')} · {r.shiftName}:{' '}
                  {r.action === 'create' ? t('items.actions.create') : <ItemStatusTag type={type} status={r.statusTo ?? ''} />}
                </Typography.Text>
              ))}
            </Flex>
          )}
          <Divider titlePlacement="start">{t('items.history')}</Divider>
          {(detail.data?.history ?? []).length === 0 ? (
            <Empty />
          ) : (
            <Timeline
              items={detail.data!.history.map((h, i) => ({
                key: i,
                children: (
                  <>
                    <Typography.Text strong>{t(`items.actions.${h.action}`)}</Typography.Text>{' '}
                    <Typography.Text type="secondary">
                      {fmt(h.createdAt)} · {h.authorName ?? ''}
                      {h.shiftDate ? ` · ${h.assetCode ?? ''} ${dayjs(h.shiftDate).format('DD.MM')}` : ''}
                      {h.taskNumber ? ` · #${h.taskNumber}` : ''}
                    </Typography.Text>
                    <div>
                      {Object.entries(h.changes).map(([key, change]) => {
                        const field = key.startsWith('attributes.') ? key.slice('attributes.'.length) : undefined
                        const pair = Array.isArray(change) ? change : [undefined, change]
                        const show = (v: unknown) =>
                          key === 'status' ? (type?.statuses.find((s) => s.code === v) ? localized(type.statuses.find((s) => s.code === v)!.label, lang) : String(v ?? '—'))
                          : field ? fieldText(type, field, v)
                          : String(v ?? '—')
                        const label = field
                          ? localized(type?.fields.find((f) => f.key === field)?.label, lang) || field
                          : t(`items.${key}`, { defaultValue: key })
                        return (
                          <div key={key}>
                            {label}: {Array.isArray(change) ? `${show(pair[0])} → ${show(pair[1])}` : show(change)}
                          </div>
                        )
                      })}
                    </div>
                  </>
                ),
              }))}
            />
          )}
        </div>
      )}
      {item && (
        <ItemFormModal
          open={editing}
          title={`${item.number} · ${t('items.edit')}`}
          types={types.data ?? []}
          typeLocked
          creationLocked={item.locked}
          value={{
            typeId: item.typeId,
            status: item.status,
            attributes: item.attributes,
            latitude: item.latitude ?? undefined,
            longitude: item.longitude ?? undefined,
          }}
          loading={update.isPending}
          onSubmit={onSubmit}
          onCancel={() => setEditing(false)}
        />
      )}
    </Drawer>
  )
}
