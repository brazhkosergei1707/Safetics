import { DatePicker, Drawer, Flex, Select, Table, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { useProject } from '../../api/projects'
import { type ServiceItem, useCustomerServices, useServiceTypes } from '../../api/services'
import { useCustomerTasks, useServiceTasks, useTaskTypes } from '../../api/tasks'
import { localized } from '../../i18n/localized'
import { overlaps } from '../tasks/period'
import { TaskDrawer } from '../tasks/TaskDrawer'
import { TaskTable } from '../tasks/TaskTable'

const STATUS_COLORS: Record<string, string> = {
  planned: 'blue',
  in_progress: 'green',
  completed: 'default',
  cancelled: 'red',
}

/** Період послуги: факт. або план. початок — факт. або план. завершення (YYYY-MM-DD). */
function servicePeriod(s: ServiceItem): [string, string] {
  const start = s.actualStart ? dayjs(s.actualStart).format('YYYY-MM-DD') : (s.plannedStart ?? dayjs(s.createdAt).format('YYYY-MM-DD'))
  const end = s.actualEnd ? dayjs(s.actualEnd).format('YYYY-MM-DD') : (s.plannedEnd || '9999-12-31')
  return [start, end]
}

/**
 * Послуги замовника на всіх видимих проєктах (заплановані, у роботі, завершені) з фільтрами за типом і
 * датами. Клік — задачі послуги (головна, інші, змінні рапорти) з фільтрами за типом і датами.
 */
export function CustomerServices({ customerId }: { customerId: string }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const services = useCustomerServices(customerId)
  const types = useServiceTypes(true)
  const [typeIds, setTypeIds] = useState<string[]>([])
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null)
  const [selected, setSelected] = useState<ServiceItem>()

  const typeById = useMemo(() => new Map((types.data ?? []).map((tt) => [tt.id, tt])), [types.data])
  const present = [...new Set((services.data ?? []).map((s) => s.typeId))]
  const rows = (services.data ?? []).filter(
    (s) => (typeIds.length === 0 || typeIds.includes(s.typeId)) && overlaps(servicePeriod(s), range),
  )
  const fmt = (v?: string | null) => (v ? dayjs(v).format('DD.MM.YYYY') : '…')

  return (
    <div data-testid="customer-services">
      <Flex gap={8} wrap style={{ marginBottom: 12 }}>
        <Select
          mode="multiple"
          allowClear
          data-testid="customer-services-type"
          placeholder={t('customers.allServiceTypes')}
          value={typeIds}
          onChange={setTypeIds}
          style={{ minWidth: 220 }}
          options={present.map((id) => ({ value: id, label: localized(typeById.get(id)?.name, lang) }))}
        />
        <DatePicker.RangePicker
          allowEmpty={[true, true]}
          format="DD.MM.YYYY"
          value={range}
          onChange={(value) => setRange(value)}
        />
      </Flex>
      <Table<ServiceItem>
        rowKey="id"
        size="small"
        loading={services.isPending}
        dataSource={rows}
        pagination={{ pageSize: 20, hideOnSinglePage: true }}
        scroll={{ x: 'max-content' }}
        locale={{ emptyText: t('customers.noServices') }}
        onRow={(s) => ({ onClick: () => setSelected(s), style: { cursor: 'pointer' } })}
        columns={[
          {
            title: t('services.code'),
            key: 'code',
            render: (_, s) => <Typography.Link>{s.name && s.name !== s.code ? `${s.code} · ${s.name}` : s.code}</Typography.Link>,
          },
          { title: t('nav.projects'), dataIndex: 'projectCode' },
          { title: t('assignments.type'), key: 'type', render: (_, s) => localized(typeById.get(s.typeId)?.name, lang) },
          {
            title: t('projects.statusLabel'),
            key: 'status',
            render: (_, s) => <Tag color={STATUS_COLORS[s.status]}>{t(`services.status.${s.status}`)}</Tag>,
          },
          {
            title: t('services.dates'),
            key: 'dates',
            render: (_, s) =>
              s.actualStart
                ? `${fmt(s.actualStart)} – ${fmt(s.actualEnd)}`
                : s.plannedStart
                  ? `${t('services.planShort')} ${fmt(s.plannedStart)} – ${fmt(s.plannedEnd)}`
                  : '',
          },
        ]}
      />
      <ServiceTasksDrawer service={selected} onClose={() => setSelected(undefined)} />
    </div>
  )
}

/** Задачі послуги (з картки замовника): фільтри за типом, станом і датами; задача відкривається поверх. */
function ServiceTasksDrawer({ service, onClose }: { service?: ServiceItem; onClose: () => void }) {
  const { t } = useTranslation()
  const { data: session } = useSession()
  const canSeeTasks = hasPermission(session, 'task.view')
  const tasks = useServiceTasks(service?.id, !!service && canSeeTasks)
  const types = useTaskTypes(true, !!service && canSeeTasks)
  const project = useProject(service && canSeeTasks ? service.projectId : undefined)
  const [taskId, setTaskId] = useState<string>()

  return (
    <Drawer
      open={!!service}
      onClose={onClose}
      size={760}
      destroyOnHidden
      title={service ? `${service.projectCode} · ${service.code}` : ''}
    >
      {canSeeTasks ? (
        <TaskTable
          tasks={tasks.data ?? []}
          types={types.data ?? []}
          loading={tasks.isPending}
          onOpen={setTaskId}
          filters
          testId="customer-service-tasks"
        />
      ) : (
        <Typography.Text type="secondary">{t('customers.noTaskAccess')}</Typography.Text>
      )}
      {project.data && (
        <TaskDrawer
          open={!!taskId}
          project={project.data}
          types={types.data ?? []}
          taskId={taskId}
          onClose={() => setTaskId(undefined)}
          onOpenTask={setTaskId}
          onAddChild={() => undefined}
        />
      )}
    </Drawer>
  )
}

/**
 * Задачі замовника (типи із «Замовник у задачі») на всіх видимих проєктах: фільтри за типом, станом і
 * датами; задача відкривається поверх (у своєму проєкті).
 */
export function CustomerTasks({ customerId }: { customerId: string }) {
  const { t } = useTranslation()
  const { data: session } = useSession()
  const canSeeTasks = hasPermission(session, 'task.view')
  const tasks = useCustomerTasks(customerId, canSeeTasks)
  const types = useTaskTypes(true, canSeeTasks)
  const [taskId, setTaskId] = useState<string>()
  const opened = (tasks.data ?? []).find((task) => task.id === taskId)
  const project = useProject(opened?.projectId)

  if (!canSeeTasks) return <Typography.Text type="secondary">{t('customers.noTaskAccess')}</Typography.Text>
  return (
    <>
      <TaskTable
        tasks={tasks.data ?? []}
        types={types.data ?? []}
        loading={tasks.isPending}
        onOpen={setTaskId}
        filters
        testId="customer-tasks"
      />
      {project.data && (
        <TaskDrawer
          open={!!taskId}
          project={project.data}
          types={types.data ?? []}
          taskId={taskId}
          onClose={() => setTaskId(undefined)}
          onOpenTask={setTaskId}
          onAddChild={() => undefined}
        />
      )}
    </>
  )
}
