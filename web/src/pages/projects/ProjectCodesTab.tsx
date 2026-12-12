import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { App, Button, Flex, Popconfirm, Select, Table, Tag, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { errorMessage } from '../../api/formErrors'
import type { Project } from '../../api/projects'
import {
  type ActivityCode,
  useActivityCodes,
  useAddProjectCodes,
  useProjectActivityCodes,
  useRemoveProjectCode,
} from '../../api/reportCatalogs'
import { localized } from '../../i18n/localized'
import { unitLabel } from '../shifts/volume'

const CATEGORY_COLORS: Record<ActivityCode['category'], string> = {
  productive: 'green',
  contractor_npt: 'red',
  client_standby: 'orange',
  other: 'default',
}

/**
 * Коди операцій проєкту: з довідника компанії обираються ті, що діють на цьому проєкті (СПО оплачуване
 * чи ні). У рапортах проєкту — лише вони. Змінює той, хто керує проєктом; решта — перегляд.
 */
export function ProjectCodesTab({ project }: { project: Project }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const { data: session } = useSession()
  const canManage = hasPermission(session, 'project.manage') && project.status === 'active'
  const projectCodes = useProjectActivityCodes(project.id)
  const companyCodes = useActivityCodes(false, canManage)
  const add = useAddProjectCodes(project.id)
  const remove = useRemoveProjectCode(project.id)
  const [selected, setSelected] = useState<string[]>([])

  const inProject = new Set((projectCodes.data ?? []).map((c) => c.id))
  const available = (companyCodes.data ?? []).filter((c) => !inProject.has(c.id))
  const label = (c: ActivityCode) => `${c.code} · ${localized(c.name, lang)}`
  const onError = (e: Error) => message.error(errorMessage(e, t))

  return (
    <>
      <Typography.Paragraph type="secondary">{t('projectCodes.hint')}</Typography.Paragraph>
      {canManage && (
        <Flex gap={8} wrap style={{ marginBottom: 16 }}>
          <Select
            mode="multiple"
            allowClear
            data-testid="project-codes-select"
            placeholder={t('projectCodes.choose')}
            value={selected}
            onChange={setSelected}
            style={{ minWidth: 360 }}
            showSearch={{ optionFilterProp: 'label' }}
            options={available.map((c) => ({ value: c.id, label: label(c) }))}
          />
          <Button
            type="primary"
            icon={<PlusOutlined />}
            disabled={selected.length === 0}
            loading={add.isPending}
            onClick={() => add.mutate(selected, { onSuccess: () => setSelected([]), onError })}
          >
            {t('projectCodes.add')}
          </Button>
          <Button
            disabled={available.length === 0}
            loading={add.isPending}
            onClick={() => add.mutate(available.map((c) => c.id), { onError })}
          >
            {t('projectCodes.addAll')}
          </Button>
        </Flex>
      )}
      <Table<ActivityCode>
        rowKey="id"
        size="middle"
        pagination={false}
        loading={projectCodes.isPending}
        dataSource={projectCodes.data ?? []}
        locale={{ emptyText: t('projectCodes.empty') }}
        columns={[
          { title: t('projectCodes.code'), dataIndex: 'code' },
          { title: t('projectCodes.name'), key: 'name', render: (_, c) => localized(c.name, lang) },
          {
            title: t('reportCatalogs.category'),
            key: 'category',
            render: (_, c) => <Tag color={CATEGORY_COLORS[c.category]}>{t(`reportCatalogs.categories.${c.category}`)}</Tag>,
          },
          {
            title: t('reportCatalogs.billable'),
            key: 'billable',
            render: (_, c) => (c.billable ? <Tag color="green">{t('reportCatalogs.billable')}</Tag> : '—'),
          },
          {
            title: t('reportCatalogs.volumeKind'),
            key: 'volumeKind',
            render: (_, c) =>
              c.volumeKind === 'none' ? '' : `${t(`reportCatalogs.volumeKinds.${c.volumeKind}`)}, ${unitLabel(t, c.unit)}`,
          },
          ...(canManage
            ? [
                {
                  key: 'actions',
                  align: 'right' as const,
                  render: (_: unknown, c: ActivityCode) => (
                    <Popconfirm title={t('projectCodes.removeConfirm')} onConfirm={() => remove.mutate(c.id, { onError })}>
                      <Button type="text" size="small" danger icon={<DeleteOutlined />} aria-label={t('common.delete')} />
                    </Popconfirm>
                  ),
                },
              ]
            : []),
        ]}
      />
    </>
  )
}
