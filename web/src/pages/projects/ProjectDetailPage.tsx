import { ProjectStockTab } from '../warehouse/ProjectStockTab'
import { ArrowLeftOutlined } from '@ant-design/icons'
import { App, Button, Flex, Popconfirm, Result, Spin, Tabs, Tag, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useParams } from 'react-router'
import { hasPermission, useSession } from '../../api/auth'
import { ApiError } from '../../api/client'
import { errorMessage } from '../../api/formErrors'
import { useCloseProject, useProject } from '../../api/projects'
import { ProjectCloseModal } from './ProjectCloseModal'
import { ProjectCalendarTab } from '../plans/ProjectCalendarTab'
import { ProjectAccessTab } from './ProjectAccessTab'
import { ProjectCodesTab } from './ProjectCodesTab'
import { ProjectEquipmentTab } from './ProjectEquipmentTab'
import { ProjectGeneralTab } from './ProjectGeneralTab'
import { ProjectPeopleTab } from './ProjectPeopleTab'
import { ProjectServicesTab } from '../services/ProjectServicesTab'
import { ProjectMonthlyTab } from '../monthly/ProjectMonthlyTab'
import { ProjectTasksTab } from '../tasks/ProjectTasksTab'
import { ShiftSchedulesTab } from './ShiftSchedulesTab'

export function ProjectDetailPage() {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const { id } = useParams()
  const { data: session } = useSession()
  const project = useProject(id)
  const close = useCloseProject()
  const [closing, setClosing] = useState(false)

  if (project.isPending) return <Spin />
  if (project.isError || !project.data) {
    const notFound = project.error instanceof ApiError && project.error.status === 404
    return (
      <Result
        status={notFound ? '404' : 'error'}
        title={notFound ? t('projects.notFound') : t('errors.serverUnavailable')}
        extra={<Link to="/projects">{t('projects.backToList')}</Link>}
      />
    )
  }

  const p = project.data
  const closed = p.status === 'closed'

  return (
    <>
      <Link to="/projects">
        <ArrowLeftOutlined /> {t('nav.projects')}
      </Link>
      <Flex justify="space-between" align="center" style={{ margin: '8px 0 16px' }} wrap gap={8}>
        <Flex align="center" gap={12}>
          <Typography.Title level={2} style={{ margin: 0 }}>
            {p.code} · {p.name}
          </Typography.Title>
          <Tag color={closed ? undefined : 'green'}>{t(`projects.status.${p.status}`)}</Tag>
        </Flex>
        {hasPermission(session, 'project.create') &&
          (closed ? (
            <Popconfirm
              title={t('projects.reopenConfirm')}
              onConfirm={() =>
                close.mutate({ id: p.id, reopen: true }, { onError: (error) => message.error(errorMessage(error, t)) })
              }
            >
              <Button loading={close.isPending}>{t('projects.reopen')}</Button>
            </Popconfirm>
          ) : (
            <Button onClick={() => setClosing(true)}>{t('projects.close')}</Button>
          ))}
        {closing && <ProjectCloseModal project={p} open onClose={() => setClosing(false)} />}
      </Flex>

      <Tabs
        items={[
          { key: 'services', label: t('projects.tabs.services'), children: <ProjectServicesTab project={p} /> },
          ...(hasPermission(session, 'task.view')
            ? [
                { key: 'tasks', label: t('projects.tabs.tasks'), children: <ProjectTasksTab project={p} /> },
                ...(hasPermission(session, 'plan.view')
                  ? [{ key: 'calendar', label: t('projects.tabs.calendar'), children: <ProjectCalendarTab project={p} /> }]
                  : []),
                { key: 'monthly', label: t('projects.tabs.monthly'), children: <ProjectMonthlyTab project={p} /> },
              ]
            : []),
          { key: 'general', label: t('projects.tabs.general'), children: <ProjectGeneralTab project={p} /> },
          { key: 'shifts', label: t('projects.tabs.shifts'), children: <ShiftSchedulesTab project={p} /> },
          ...(hasPermission(session, 'task.view')
            ? [{ key: 'codes', label: t('projects.tabs.codes'), children: <ProjectCodesTab project={p} /> }]
            : []),
          { key: 'people', label: t('projects.tabs.people'), children: <ProjectPeopleTab project={p} /> },
          ...(hasPermission(session, 'asset.view')
            ? [{ key: 'equipment', label: t('projects.tabs.equipment'), children: <ProjectEquipmentTab project={p} /> }]
            : []),
          ...(hasPermission(session, 'warehouse.project') || hasPermission(session, 'warehouse.view')
            ? [{ key: 'stock', label: t('projects.tabs.stock'), children: <ProjectStockTab project={p} /> }]
            : []),
          ...(hasPermission(session, 'project.access')
            ? [{ key: 'access', label: t('projects.tabs.access'), children: <ProjectAccessTab project={p} /> }]
            : []),
        ]}
      />
    </>
  )
}
