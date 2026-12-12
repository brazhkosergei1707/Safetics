import { PlusOutlined } from '@ant-design/icons'
import { App, Button, Divider, Flex, Table } from 'antd'
import dayjs from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { errorMessage } from '../../api/formErrors'
import { type Item, useCreateItem, useItems, useItemTypes } from '../../api/items'
import { localized } from '../../i18n/localized'
import { ItemDrawer, ItemStatusTag } from './ItemDrawer'
import { ItemFormModal, type ItemFormValues } from './ItemFormModal'

/**
 * Елементи задачі або послуги: список, картка; «+ Новий елемент» — менеджер і супервайзер проєкту
 * (canCreate). Нумерація — у межах послуги.
 */
export function ItemsBlock({ taskId, serviceId, canCreate }: { taskId?: string; serviceId?: string; canCreate: boolean }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const items = useItems(taskId ? { taskId } : { serviceId }, { limit: 200, offset: 0 })
  const types = useItemTypes(true)
  const create = useCreateItem()
  const [adding, setAdding] = useState(false)
  const [openId, setOpenId] = useState<string>()
  const typeById = new Map((types.data ?? []).map((x) => [x.id, x]))

  const onSubmit = (values: ItemFormValues) =>
    create.mutate(
      {
        taskId,
        serviceId,
        body: {
          typeId: values.typeId!,
          status: values.status,
          attributes: Object.fromEntries(
            Object.entries(values.attributes ?? {}).filter(([, v]) => v !== undefined && v !== null && v !== ''),
          ),
          latitude: values.latitude,
          longitude: values.longitude,
        },
      },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          setAdding(false)
        },
        onError: (e) => message.error(errorMessage(e, t)),
      },
    )

  return (
    <div data-testid="items-block">
      <Divider titlePlacement="start">{t('items.title')}</Divider>
      {canCreate && (
        <Flex justify="flex-end" style={{ marginBottom: 8 }}>
          <Button size="small" icon={<PlusOutlined />} onClick={() => setAdding(true)}>
            {t('items.new')}
          </Button>
        </Flex>
      )}
      <Table<Item>
        size="small"
        rowKey="id"
        pagination={false}
        loading={items.isPending}
        locale={{ emptyText: t('items.empty') }}
        dataSource={items.data?.items ?? []}
        onRow={(r) => ({ onClick: () => setOpenId(r.id), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('items.number'), dataIndex: 'number', width: 90 },
          { title: t('items.type'), render: (_, r) => localized(r.typeName, lang) },
          { title: t('items.status'), render: (_, r) => <ItemStatusTag type={typeById.get(r.typeId)} status={r.status} /> },
          { title: t('items.foundAt'), render: (_, r) => dayjs(r.foundAt).format('DD.MM.YYYY') },
        ]}
      />
      <ItemFormModal
        open={adding}
        title={t('items.new')}
        types={(types.data ?? []).filter((x) => !x.archived)}
        loading={create.isPending}
        onSubmit={onSubmit}
        onCancel={() => setAdding(false)}
      />
      <ItemDrawer id={openId} onClose={() => setOpenId(undefined)} />
    </div>
  )
}
