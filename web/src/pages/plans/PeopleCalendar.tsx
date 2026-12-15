import { Button, Empty, Flex, Input, Modal, Select, Spin, Switch, Tooltip, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { type CSSProperties, type ReactNode, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { type PlanCrewFact, type PlanPersonTask, usePeoplePlan } from '../../api/plans'
import type { Project } from '../../api/projects'
import { type TaskType, useTaskTypes } from '../../api/tasks'
import { localized } from '../../i18n/localized'
import { TaskDrawer } from '../tasks/TaskDrawer'

const DATE = 'YYYY-MM-DD'

/** Кольори смуг задач за категорією статусу. */
const CATEGORY_STYLE: Record<string, { background: string; border: string; color?: string }> = {
  new: { background: '#fafafa', border: '#8c8c8c' },
  active: { background: '#e6f4ff', border: '#1677ff' },
  review: { background: '#fff7e6', border: '#fa8c16' },
  done: { background: '#f6ffed', border: '#52c41a' },
  cancelled: { background: '#f5f5f5', border: '#bfbfbf', color: '#8c8c8c' },
}

/** Задачі людини по доріжках: ті, що перетинаються, — одна під одною. */
function lanes(tasks: PlanPersonTask[]): PlanPersonTask[][] {
  const result: PlanPersonTask[][] = []
  for (const task of [...tasks].sort((a, b) => a.startDate.localeCompare(b.startDate))) {
    const lane = result.find((l) => l[l.length - 1].endDate < task.startDate)
    if (lane) lane.push(task)
    else result.push([task])
  }
  return result
}

interface DrawerState {
  open: boolean
  taskId?: string
  newType?: TaskType
  parentId?: string
  prefill?: { assigneeId?: string; plannedStart?: string }
}

interface Props {
  project: Project
  from: Dayjs
  to: Dayjs
  days: Dayjs[]
  compact: boolean
}

/**
 * Календар персоналу: люди проєкту × дні. Смуги — задачі, де людина виконавець (колір — категорія
 * статусу, червона рамка — прострочена), ✓ — участь у бригаді зміни. Фільтри: ім'я, посади, задачі змін.
 */
export function PeopleCalendar({ project, from, to, days, compact }: Props) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const plan = usePeoplePlan(project.id, from.format(DATE), to.format(DATE))
  const types = useTaskTypes(true)
  const [search, setSearch] = useState('')
  const [positions, setPositions] = useState<string[]>([])
  const [showShift, setShowShift] = useState(false)
  const [drawer, setDrawer] = useState<DrawerState>({ open: false })
  const [choose, setChoose] = useState<{ assigneeId: string; plannedStart: string }>()

  const dayKeys = days.map((d) => d.format(DATE))
  const today = dayjs().format(DATE)
  const canCreate = plan.data?.canCreate ?? false
  const typeList = useMemo(() => types.data ?? [], [types.data])
  // Задачі, що керують статусом послуги, створюються лише разом з послугою
  const activeTypes = typeList.filter((tt) => !tt.archived && !tt.syncService)

  const people = useMemo(() => plan.data?.people ?? [], [plan.data])
  const positionOptions = useMemo(() => {
    const map = new Map<string, string>()
    for (const p of people) map.set(p.positionId, localized(p.positionName, lang))
    return [...map].map(([value, label]) => ({ value, label })).sort((a, b) => a.label.localeCompare(b.label))
  }, [people, lang])
  const visible = people.filter(
    (p) =>
      (!search.trim() || p.fullName.toLowerCase().includes(search.trim().toLowerCase())) &&
      (positions.length === 0 || positions.includes(p.positionId)),
  )
  const crewByCell = useMemo(() => {
    const map = new Map<string, PlanCrewFact[]>()
    for (const c of plan.data?.crew ?? []) {
      const key = `${c.personnelId}|${c.date}`
      map.set(key, [...(map.get(key) ?? []), c])
    }
    return map
  }, [plan.data])
  const tasks = (plan.data?.tasks ?? []).filter((task) => showShift || !task.shiftTask)

  const column = (date: string) => {
    if (date < dayKeys[0]) return 2
    if (date > dayKeys[dayKeys.length - 1]) return dayKeys.length + 2
    return dayKeys.indexOf(date) + 2
  }

  const startTask = (assigneeId: string, plannedStart: string) => {
    if (activeTypes.length === 1) setDrawer({ open: true, newType: activeTypes[0], prefill: { assigneeId, plannedStart } })
    else setChoose({ assigneeId, plannedStart })
  }

  let row = 2
  const cells: ReactNode[] = []
  for (const person of visible) {
    const personLanes = lanes(tasks.filter((task) => task.personnelId === person.personnelId))
    const laneCount = Math.max(1, personLanes.length)
    const start = row
    const span = laneCount + 1
    const assigned = (date: string) =>
      person.assignments.some((a) => a.startDate <= date && (!a.endDate || a.endDate >= date))
    cells.push(
      <div
        key={`label-${person.personnelId}`}
        data-testid={`person-${person.fullName}`}
        style={{ gridColumn: 1, gridRow: `${start} / span ${span}`, ...cellBorder, padding: '6px 8px', background: '#fafafa' }}
      >
        <Typography.Text strong>{person.fullName}</Typography.Text>
        <div>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {localized(person.positionName, lang)}
          </Typography.Text>
        </div>
        {!person.userId && (
          <Typography.Text type="secondary" style={{ fontSize: 11 }}>
            {t('plan.noLogin')}
          </Typography.Text>
        )}
      </div>,
    )
    days.forEach((d, i) => {
      const key = dayKeys[i]
      const on = assigned(key)
      const weekend = d.day() === 0 || d.day() === 6
      const clickable =
        canCreate && on && !!person.userId && project.status === 'active' && activeTypes.length > 0
      cells.push(
        <div
          key={`bg-${person.personnelId}-${key}`}
          data-testid={`pcell-${person.fullName}-${key}`}
          onClick={clickable ? () => startTask(person.userId!, key) : undefined}
          title={clickable ? t('tasks.add') : on ? undefined : t('plan.notAssigned')}
          style={{
            gridColumn: i + 2,
            gridRow: `${start} / span ${span}`,
            ...cellBorder,
            background: !on ? '#f0f0f0' : key === today ? '#fffbe6' : weekend ? '#fafafa' : undefined,
            cursor: clickable ? 'pointer' : undefined,
          }}
        />,
      )
      const crew = crewByCell.get(`${person.personnelId}|${key}`) ?? []
      if (crew.length > 0) {
        cells.push(
          <div
            key={`crew-${person.personnelId}-${key}`}
            data-testid={`crew-${person.fullName}-${key}`}
            style={{ gridColumn: i + 2, gridRow: start + laneCount, zIndex: 1, padding: '2px 4px', fontSize: 11, lineHeight: 1.3 }}
          >
            {crew.map((c) => (
              <Tooltip
                key={c.shiftId}
                title={
                  t('plan.crewTooltip', { unit: c.assetCode, shift: c.shiftName, hours: (c.minutes / 60).toFixed(1) }) +
                  (c.lead ? ` · ${t('plan.crewLead')}` : '')
                }
              >
                <div style={{ color: '#595959', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                  ✓ {c.assetCode}
                </div>
              </Tooltip>
            ))}
          </div>,
        )
      }
    })
    personLanes.forEach((lane, laneIndex) =>
      lane.forEach((task) => {
        const style = CATEGORY_STYLE[task.statusCategory] ?? CATEGORY_STYLE.new
        const border = task.overdue ? '#ff4d4f' : style.border
        cells.push(
          <Tooltip
            key={`task-${task.id}`}
            title={
              <>
                #{task.number} {task.title}
                <br />
                {t(`tasks.category.${task.statusCategory}`, { defaultValue: task.status })} ·{' '}
                {dayjs(task.startDate).format('DD.MM')} – {dayjs(task.endDate).format('DD.MM')}
                {task.overdue && (
                  <>
                    <br />
                    {t('plan.overdue')}
                  </>
                )}
              </>
            }
          >
            <div
              data-testid={`ptask-${task.number}`}
              onClick={() => setDrawer({ open: true, taskId: task.id })}
              style={{
                gridColumn: `${column(task.startDate)} / ${column(task.endDate) + 1}`,
                gridRow: start + laneIndex,
                zIndex: 2,
                margin: '4px 2px',
                padding: '2px 6px',
                borderRadius: 4,
                border: `1px solid ${border}`,
                borderLeft: `4px solid ${border}`,
                background: style.background,
                color: style.color,
                textDecoration: task.statusCategory === 'cancelled' ? 'line-through' : undefined,
                fontSize: 12,
                whiteSpace: 'nowrap',
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                cursor: 'pointer',
              }}
            >
              #{task.number} {task.title}
            </div>
          </Tooltip>,
        )
      }),
    )
    row += span
  }

  return (
    <>
      <Flex gap={8} align="center" wrap style={{ marginBottom: 12 }}>
        <Input.Search
          allowClear
          placeholder={t('plan.searchName')}
          value={search}
          onChange={(e) => setSearch(e.target.value)}
          style={{ width: 220 }}
          data-testid="people-search"
        />
        <Select
          mode="multiple"
          allowClear
          placeholder={t('plan.positions')}
          value={positions}
          onChange={setPositions}
          options={positionOptions}
          style={{ minWidth: 220 }}
          data-testid="people-positions"
        />
        <Flex gap={6} align="center">
          <Switch size="small" checked={showShift} onChange={setShowShift} data-testid="people-shift-tasks" />
          <Typography.Text>{t('plan.showShiftTasks')}</Typography.Text>
        </Flex>
        <Typography.Text type="secondary">✓ {t('plan.legendCrew')}</Typography.Text>
      </Flex>
      <div style={{ overflowX: 'auto' }}>
        {plan.isPending ? (
          <Spin />
        ) : people.length === 0 ? (
          <Empty description={t('plan.noPeople')} />
        ) : (
          <div
            data-testid="people-grid"
            style={{
              display: 'grid',
              gridTemplateColumns: `180px repeat(${days.length}, ${compact ? 'minmax(44px, 1fr)' : 'minmax(96px, 1fr)'})`,
              gridAutoRows: 'minmax(30px, auto)',
              border: '1px solid #f0f0f0',
              minWidth: 180 + days.length * (compact ? 44 : 96),
            }}
          >
            <div style={{ gridColumn: 1, gridRow: 1, ...cellBorder, background: '#fafafa' }} />
            {days.map((d, i) => (
              <div
                key={dayKeys[i]}
                style={{
                  gridColumn: i + 2,
                  gridRow: 1,
                  ...cellBorder,
                  textAlign: 'center',
                  padding: '4px 0',
                  fontSize: 12,
                  background: dayKeys[i] === today ? '#fffbe6' : '#fafafa',
                  color: d.day() === 0 || d.day() === 6 ? '#cf1322' : undefined,
                }}
              >
                {!compact && <div>{t(`plan.weekdays.${d.day()}`)}</div>}
                <strong>{compact ? d.format('D') : d.format('DD.MM')}</strong>
              </div>
            ))}
            {cells}
          </div>
        )}
      </div>

      {choose && (
        <Modal open title={t('plan.chooseType')} footer={null} onCancel={() => setChoose(undefined)}>
          <Flex vertical gap={8}>
            {activeTypes.map((tt) => (
              <Button
                key={tt.id}
                data-testid={`ptype-${tt.code}`}
                onClick={() => {
                  setChoose(undefined)
                  setDrawer({ open: true, newType: tt, prefill: choose })
                }}
              >
                {localized(tt.name, lang)}
              </Button>
            ))}
          </Flex>
        </Modal>
      )}

      <TaskDrawer
        open={drawer.open}
        project={project}
        types={typeList}
        taskId={drawer.taskId}
        newType={drawer.newType}
        parentId={drawer.parentId}
        prefill={drawer.prefill}
        onClose={() => setDrawer({ open: false })}
        onOpenTask={(id) => setDrawer({ open: true, taskId: id })}
        onAddChild={(parent, childType) => setDrawer({ open: true, parentId: parent.id, newType: childType })}
      />
    </>
  )
}

const cellBorder: CSSProperties = { borderRight: '1px solid #f0f0f0', borderBottom: '1px solid #f0f0f0' }
