import { Flex, Select, Table, Tag, Typography } from 'antd'
import dayjs from 'dayjs'
import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router'
import { useProject } from '../../api/projects'
import { CATEGORY_COLORS, type Task, useMyTasks, useTaskTypes } from '../../api/tasks'
import { localized } from '../../i18n/localized'
import { TaskDrawer } from './TaskDrawer'
import type { TaskDrawerState } from './ProjectTasksTab'

type Category = Task['statusCategory']
const CATEGORIES: Category[] = ['new', 'active', 'review', 'done', 'cancelled']
const OPEN = new Set<Category>(['new', 'active', 'review'])

/**
 * Задачі, призначені мені, з усіх проєктів. Фільтри: тип, проєкт, статус (категорія); без статусу —
 * відкриті, «Завершена» / «Скасована» підвантажують і закриті.
 */
export function MyTasksPage() {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const [typeIds, setTypeIds] = useState<string[]>([])
  const [projectIds, setProjectIds] = useState<string[]>([])
  const [categories, setCategories] = useState<Category[]>([])
  const includeClosed = categories.some((c) => !OPEN.has(c))
  const tasks = useMyTasks(includeClosed)
  const types = useTaskTypes(true)
  const [drawer, setDrawer] = useState<TaskDrawerState & { projectId?: string }>({ open: false })
  const project = useProject(drawer.projectId)
  const typeById = new Map((types.data ?? []).map((tt) => [tt.id, tt]))

  const all = useMemo(() => tasks.data ?? [], [tasks.data])
  const typeOptions = useMemo(
    () =>
      [...new Set(all.map((task) => task.typeId))]
        .map((id) => ({ value: id, label: localized(types.data?.find((tt) => tt.id === id)?.name, lang) }))
        .sort((a, b) => a.label.localeCompare(b.label)),
    [all, types.data, lang],
  )
  const projectOptions = useMemo(
    () =>
      [...new Map(all.map((task) => [task.projectId, task.projectCode])).entries()]
        .map(([value, label]) => ({ value, label }))
        .sort((a, b) => a.label.localeCompare(b.label)),
    [all],
  )
  const rows = all.filter(
    (task) =>
      (typeIds.length === 0 || typeIds.includes(task.typeId)) &&
      (projectIds.length === 0 || projectIds.includes(task.projectId)) &&
      (categories.length === 0 ? OPEN.has(task.statusCategory) : categories.includes(task.statusCategory)),
  )

  const statusTag = (task: Task) => {
    const status = typeById.get(task.typeId)?.statuses.find((s) => s.code === task.status)
    return <Tag color={CATEGORY_COLORS[task.statusCategory]}>{localized(status?.label, lang) || task.status}</Tag>
  }

  return (
    <>
      <Flex justify="space-between" align="center" style={{ marginBottom: 16 }}>
        <Typography.Title level={2} style={{ margin: 0 }}>
          {t('nav.myTasks')}
        </Typography.Title>
      </Flex>
      <Flex gap={8} wrap style={{ marginBottom: 12 }}>
        <Select
          mode="multiple"
          allowClear
          data-testid="my-tasks-type"
          placeholder={t('tasks.allTypes')}
          value={typeIds}
          onChange={setTypeIds}
          options={typeOptions}
          style={{ minWidth: 220 }}
        />
        <Select
          mode="multiple"
          allowClear
          data-testid="my-tasks-project"
          placeholder={t('tasks.allProjectsShort')}
          value={projectIds}
          onChange={setProjectIds}
          options={projectOptions}
          style={{ minWidth: 200 }}
        />
        <Select
          mode="multiple"
          allowClear
          data-testid="my-tasks-status"
          placeholder={t('tasks.openStatuses')}
          value={categories}
          onChange={setCategories}
          options={CATEGORIES.map((c) => ({ value: c, label: t(`tasks.category.${c}`) }))}
          style={{ minWidth: 220 }}
        />
      </Flex>
      <Table<Task>
        rowKey="id"
        size="middle"
        loading={tasks.isPending}
        dataSource={rows}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        locale={{ emptyText: t('tasks.noMine') }}
        columns={[
          {
            title: t('tasks.title'),
            key: 'title',
            render: (_, task) => (
              <Flex gap={6}>
                <Typography.Text type="secondary">#{task.number}</Typography.Text>
                <Typography.Link onClick={() => setDrawer({ open: true, taskId: task.id, projectId: task.projectId })}>
                  {task.title}
                </Typography.Link>
              </Flex>
            ),
          },
          {
            title: t('nav.projects'),
            key: 'project',
            render: (_, task) => <Link to={`/projects/${task.projectId}`}>{task.projectCode}</Link>,
          },
          { title: t('projects.statusLabel'), key: 'status', render: (_, task) => statusTag(task) },
          { title: t('tasks.subject'), key: 'subject', render: (_, task) => task.serviceCode ?? task.assetCode ?? '' },
          {
            title: t('services.plannedEnd'),
            key: 'plannedEnd',
            render: (_, task) => {
              if (!task.plannedEnd) return ''
              const overdue = task.statusCategory !== 'done' && task.statusCategory !== 'cancelled' && dayjs(task.plannedEnd).isBefore(dayjs(), 'day')
              return <Typography.Text type={overdue ? 'danger' : undefined}>{dayjs(task.plannedEnd).format('DD.MM.YYYY')}</Typography.Text>
            },
          },
        ]}
      />
      {project.data && (
        <TaskDrawer
          open={drawer.open}
          project={project.data}
          types={types.data ?? []}
          taskId={drawer.taskId}
          newType={drawer.newType}
          parentId={drawer.parentId}
          onClose={() => setDrawer({ open: false })}
          onOpenTask={(id) => setDrawer({ open: true, taskId: id, projectId: drawer.projectId })}
          onAddChild={(parent, childType) =>
            setDrawer({ open: true, parentId: parent.id, newType: childType, projectId: parent.projectId })
          }
        />
      )}
    </>
  )
}
