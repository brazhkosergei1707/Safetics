import { DatePicker, Flex, Segmented, Select, Table, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { CATEGORY_COLORS, type Task, type TaskType } from '../../api/tasks'
import { localized } from '../../i18n/localized'
import { overlaps, taskPeriod } from './period'

type StateFilter = 'open' | 'done' | 'all'

const OPEN = new Set<Task['statusCategory']>(['new', 'active', 'review'])

interface Props {
  tasks: Task[]
  types: TaskType[]
  loading?: boolean
  onOpen: (id: string) => void
  /** Фільтри за типом і станом над таблицею */
  filters?: boolean
  testId?: string
}

/** Плаский список задач (картка послуги, задачі обладнання): тип, статус, виконавець, дати; фільтри за типом, станом і датами. */
export function TaskTable({ tasks, types, loading, onOpen, filters = false, testId }: Props) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const [typeIds, setTypeIds] = useState<string[]>([])
  const [state, setState] = useState<StateFilter>('all')
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null)
  const typeById = useMemo(() => new Map(types.map((tt) => [tt.id, tt])), [types])

  const present = useMemo(() => [...new Set(tasks.map((task) => task.typeId))], [tasks])
  const rows = tasks.filter(
    (task) =>
      (typeIds.length === 0 || typeIds.includes(task.typeId)) &&
      (state === 'all' || (state === 'open' ? OPEN.has(task.statusCategory) : !OPEN.has(task.statusCategory))) &&
      overlaps(taskPeriod(task), range),
  )

  const statusTag = (task: Task) => {
    const status = typeById.get(task.typeId)?.statuses.find((s) => s.code === task.status)
    const color = status?.color && status.color !== 'default' ? status.color : CATEGORY_COLORS[task.statusCategory]
    return <Tag color={color}>{localized(status?.label, lang) || task.status}</Tag>
  }

  return (
    <div data-testid={testId}>
      {filters && (
        <Flex gap={8} wrap style={{ marginBottom: 12 }}>
          <Select
            mode="multiple"
            allowClear
            data-testid={testId ? `${testId}-type` : undefined}
            placeholder={t('tasks.allTypes')}
            value={typeIds}
            onChange={setTypeIds}
            style={{ minWidth: 240 }}
            options={present.map((id) => ({ value: id, label: localized(typeById.get(id)?.name, lang) }))}
          />
          <DatePicker.RangePicker
            allowEmpty={[true, true]}
            format="DD.MM.YYYY"
            value={range}
            onChange={(value) => setRange(value)}
            data-testid={testId ? `${testId}-dates` : undefined}
          />
          <Segmented<StateFilter>
            value={state}
            onChange={setState}
            options={[
              { value: 'open', label: t('tasks.filter.open') },
              { value: 'done', label: t('tasks.category.done') },
              { value: 'all', label: t('projects.all') },
            ]}
          />
        </Flex>
      )}
      <Table<Task>
        rowKey="id"
        size="small"
        loading={loading}
        dataSource={rows}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        scroll={{ x: 'max-content' }}
        locale={{ emptyText: t('tasks.empty') }}
        columns={[
          {
            title: t('tasks.title'),
            key: 'title',
            render: (_, task) => (
              <Flex gap={6} align="center">
                <Typography.Text type="secondary">#{task.number}</Typography.Text>
                <Typography.Link onClick={() => onOpen(task.id)}>{task.title}</Typography.Link>
              </Flex>
            ),
          },
          { title: t('assignments.type'), key: 'type', render: (_, task) => localized(typeById.get(task.typeId)?.name, lang) },
          { title: t('projects.statusLabel'), key: 'status', render: (_, task) => statusTag(task) },
          { title: t('tasks.assignee'), dataIndex: 'assigneeName' },
          ...((rows ?? []).some((task) => task.customerName)
            ? [{ title: t('projects.customer'), dataIndex: 'customerName' as const }]
            : []),
          {
            title: t('tasks.plannedStartShort'),
            key: 'plannedStart',
            render: (_, task) => dayjs(task.plannedStart).format('DD.MM.YYYY'),
          },
        ]}
      />
    </div>
  )
}

