import { DownloadOutlined, SettingOutlined } from '@ant-design/icons'
import { App, Button, Card, DatePicker, Flex, Input, Select, Table, Typography } from 'antd'
import type { Dayjs } from 'dayjs'
import dayjs from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { type Item, type ItemFilter, downloadItems, useItems, useItemTypes } from '../../api/items'
import { useProjects } from '../../api/projects'
import { localized } from '../../i18n/localized'
import { ItemDrawer, ItemStatusTag } from './ItemDrawer'
import { useFieldText } from './useFieldText'
import { ItemTypesDrawer } from './ItemTypesDrawer'

const PAGE = 50

/** Реєстр елементів: фільтри (тип, проєкт, статус, період, поле), картка з історією, експорт. */
export function ItemsPage() {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const { data: session } = useSession()
  const types = useItemTypes(true)
  const projects = useProjects()
  const fieldText = useFieldText()
  const [filter, setFilter] = useState<ItemFilter>({})
  const [page, setPage] = useState(1)
  const [openId, setOpenId] = useState<string>()
  const [typesOpen, setTypesOpen] = useState(false)
  const items = useItems(filter, { limit: PAGE, offset: (page - 1) * PAGE })
  const typeById = new Map((types.data ?? []).map((x) => [x.id, x]))
  const selectedType = filter.typeId ? typeById.get(filter.typeId) : undefined
  const change = (patch: Partial<ItemFilter>) => {
    setFilter((f) => ({ ...f, ...patch }))
    setPage(1)
  }
  const exportAs = (format: 'csv' | 'xlsx' | 'geojson') =>
    downloadItems(format, filter).catch((e: Error) => message.error(e.message))

  return (
    <Flex vertical gap={16}>
      <Flex justify="space-between" align="center">
        <Typography.Title level={3} style={{ margin: 0 }}>
          {t('items.title')}
        </Typography.Title>
        {hasPermission(session, 'catalog.manage') && (
          <Button icon={<SettingOutlined />} onClick={() => setTypesOpen(true)}>
            {t('items.types')}
          </Button>
        )}
      </Flex>
      <Typography.Text type="secondary">{t('items.hint')}</Typography.Text>
      <Card size="small">
        <Flex gap={12} wrap align="center">
          <Select
            allowClear
            data-testid="items-type"
            style={{ width: 200 }}
            placeholder={t('items.allTypes')}
            value={filter.typeId}
            onChange={(typeId: string | undefined) => change({ typeId, status: undefined, field: undefined, value: undefined })}
            options={(types.data ?? []).map((x) => ({ value: x.id, label: localized(x.name, lang) }))}
          />
          <Select
            allowClear
            showSearch={{ optionFilterProp: 'label' }}
            style={{ width: 200 }}
            placeholder={t('items.allProjects')}
            value={filter.projectId}
            onChange={(projectId: string | undefined) => change({ projectId })}
            options={(projects.data ?? []).map((p) => ({ value: p.id, label: p.code }))}
          />
          {selectedType && (
            <Select
              allowClear
              style={{ width: 180 }}
              placeholder={t('items.allStatuses')}
              value={filter.status}
              onChange={(status: string | undefined) => change({ status })}
              options={selectedType.statuses.map((s) => ({ value: s.code, label: localized(s.label, lang) }))}
            />
          )}
          <DatePicker.RangePicker
            format="DD.MM.YYYY"
            placeholder={[t('items.period'), '']}
            onChange={(range) => {
              const [from, to] = (range ?? []) as (Dayjs | null)[]
              change({ from: from?.format('YYYY-MM-DD'), to: to?.format('YYYY-MM-DD') })
            }}
          />
          {selectedType && selectedType.fields.length > 0 && (
            <>
              <Select
                allowClear
                style={{ width: 180 }}
                placeholder={t('items.field')}
                value={filter.field}
                onChange={(field: string | undefined) => change({ field })}
                options={selectedType.fields.map((f) => ({ value: f.key, label: localized(f.label, lang) }))}
              />
              <Input.Search
                allowClear
                style={{ width: 180 }}
                placeholder={t('items.fieldValue')}
                disabled={!filter.field}
                onSearch={(value) => change({ value: value || undefined })}
              />
            </>
          )}
          <Input.Search
            allowClear
            style={{ width: 180 }}
            placeholder={t('items.search')}
            onSearch={(q) => change({ q: q || undefined })}
          />
          <Flex gap={8} style={{ marginInlineStart: 'auto' }}>
            <Button icon={<DownloadOutlined />} onClick={() => exportAs('csv')}>
              CSV
            </Button>
            <Button icon={<DownloadOutlined />} onClick={() => exportAs('xlsx')}>
              XLSX
            </Button>
            <Button icon={<DownloadOutlined />} onClick={() => exportAs('geojson')}>
              GeoJSON
            </Button>
          </Flex>
        </Flex>
      </Card>
      <Table<Item>
        data-testid="items-table"
        rowKey="id"
        size="small"
        loading={items.isFetching}
        dataSource={items.data?.items ?? []}
        onRow={(r) => ({ onClick: () => setOpenId(r.id), style: { cursor: 'pointer' } })}
        pagination={{
          current: page,
          pageSize: PAGE,
          total: items.data?.total ?? 0,
          showSizeChanger: false,
          showTotal: (count) => t('items.total', { count }),
          onChange: setPage,
        }}
        columns={[
          { title: t('items.number'), dataIndex: 'number', width: 90 },
          { title: t('items.type'), render: (_, r) => localized(r.typeName, lang) },
          { title: t('items.status'), render: (_, r) => <ItemStatusTag type={typeById.get(r.typeId)} status={r.status} /> },
          { title: t('items.project'), dataIndex: 'projectCode' },
          { title: t('items.service'), render: (_, r) => r.serviceCode ?? '—' },
          { title: t('items.foundAt'), render: (_, r) => dayjs(r.foundAt).format('DD.MM.YYYY HH:mm') },
          { title: t('items.foundBy'), render: (_, r) => r.foundByName ?? '—' },
          ...(selectedType
            ? selectedType.fields.slice(0, 4).map((f) => ({
                title: localized(f.label, lang),
                key: f.key,
                render: (_: unknown, r: Item) => fieldText(selectedType, f.key, r.attributes[f.key]),
              }))
            : []),
        ]}
      />
      <ItemDrawer id={openId} onClose={() => setOpenId(undefined)} />
      <ItemTypesDrawer open={typesOpen} onClose={() => setTypesOpen(false)} />
    </Flex>
  )
}
