import { LeftOutlined, PlusOutlined, RightOutlined } from '@ant-design/icons'
import { Button, Card, DatePicker, Empty, Flex, List, Segmented, Spin, Tag, Tooltip, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { type CSSProperties, type ReactNode, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { type PlanFact, type PlanItem, useProjectPlan } from '../../api/plans'
import type { Project } from '../../api/projects'
import { PeopleCalendar } from './PeopleCalendar'
import { useProjectServices, useServiceTypes } from '../../api/services'
import { useTaskTypes } from '../../api/tasks'
import { ServiceLevelTag } from '../assets/ServiceLevelTag'
import { ServiceFormDrawer } from '../services/ServiceFormDrawer'
import { useShiftLayer } from '../shifts/shiftLayer'
import { TaskDrawer } from '../tasks/TaskDrawer'
import { type NewServiceTarget, type PlanTarget, PlanModal } from './PlanModal'

const DATE = 'YYYY-MM-DD'
type Mode = 'week' | 'month'
type View = 'units' | 'people'

const STATUS_COLORS: Record<string, { background: string; border: string }> = {
  planned: { background: '#fff7e6', border: '#fa8c16' },
  in_progress: { background: '#f6ffed', border: '#52c41a' },
  completed: { background: '#f0f5ff', border: '#2f54eb' },
  cancelled: { background: '#f5f5f5', border: '#bfbfbf' },
}

/** Статус смуги: скасована (задача чи послуга), завершена (задача чи послуга), далі — статус послуги. */
function barStatus(item: PlanItem): string {
  if (item.taskStatusCategory === 'cancelled' || item.serviceStatus === 'cancelled') return 'cancelled'
  if (item.taskStatusCategory === 'done' || item.serviceStatus === 'completed') return 'completed'
  return item.serviceStatus === 'in_progress' ? 'in_progress' : 'planned'
}

/** Понеділок тижня дати. */
function monday(day: Dayjs) {
  return day.subtract((day.day() + 6) % 7, 'day').startOf('day')
}

/** Плани бурової по доріжках: плани, що перетинаються, — одна під одною. */
function lanes(items: PlanItem[]): PlanItem[][] {
  const result: PlanItem[][] = []
  for (const item of [...items].sort((a, b) => a.startDate.localeCompare(b.startDate))) {
    const lane = result.find((l) => l[l.length - 1].endDate < item.startDate)
    if (lane) lane.push(item)
    else result.push([item])
  }
  return result
}

/**
 * Календар проєкту: основне обладнання × дні. План — смуги «свердловина з / по» (менеджер і
 * супервайзер проєкту створюють і змінюють через форму), факт — свердловини й метри з рапортів під
 * смугами. Праворуч — послуги, які ще не заплановано.
 */
export function ProjectCalendarTab({ project }: { project: Project }) {
  const { t } = useTranslation()
  const [view, setView] = useState<View>('units')
  const [mode, setMode] = useState<Mode>('week')
  const [anchor, setAnchor] = useState<Dayjs>(() => monday(dayjs()))
  const from = mode === 'week' ? anchor : anchor.startOf('month')
  const to = mode === 'week' ? anchor.add(6, 'day') : anchor.endOf('month').startOf('day')
  const plan = useProjectPlan(project.id, from.format(DATE), to.format(DATE), view === 'units')
  const [target, setTarget] = useState<PlanTarget>()
  const [newService, setNewService] = useState<NewServiceTarget>()
  /** Картка послуги поверх календаря (з форми плану чи «Не заплановані») і задача з неї */
  const [openServiceId, setOpenServiceId] = useState<string>()
  const [openTaskId, setOpenTaskId] = useState<string>()
  const projectServices = useProjectServices(project.id, !!openServiceId)
  const serviceTypes = useServiceTypes(true)
  const taskTypes = useTaskTypes(true, !!openServiceId)
  const openService = (projectServices.data ?? []).find((x) => x.id === openServiceId)
  const shifts = useShiftLayer(project, from, to, view === 'units', (date) =>
    setAnchor(mode === 'week' ? monday(date) : date.startOf('month')),
  )

  const days: Dayjs[] = []
  for (let d = from; !d.isAfter(to, 'day'); d = d.add(1, 'day')) days.push(d)
  const dayKeys = days.map((d) => d.format(DATE))
  const today = dayjs().format(DATE)
  const canEdit = plan.data?.canEdit ?? false

  const factsByCell = useMemo(() => {
    const map = new Map<string, PlanFact[]>()
    for (const f of plan.data?.facts ?? []) {
      const key = `${f.assetId}|${f.date}`
      map.set(key, [...(map.get(key) ?? []), f])
    }
    return map
  }, [plan.data])

  const move = (step: number) =>
    setAnchor(mode === 'week' ? anchor.add(step * 7, 'day') : anchor.startOf('month').add(step, 'month'))
  const switchMode = (next: Mode) => {
    setMode(next)
    // Тиждень → місяць його четверга; місяць → поточний тиждень, якщо це поточний місяць, інакше перший
    setAnchor(
      next === 'month'
        ? anchor.add(3, 'day').startOf('month')
        : monday(anchor.isSame(dayjs(), 'month') ? dayjs() : anchor.startOf('month')),
    )
  }

  const rigs = plan.data?.rigs ?? []
  const items = plan.data?.items ?? []
  const unplanned = plan.data?.unplanned ?? []
  const dayWidth = mode === 'week' ? 'minmax(96px, 1fr)' : 'minmax(44px, 1fr)'

  /** Колонка сітки для дати; плани за межами періоду обрізаються. */
  const column = (date: string) => {
    if (date < dayKeys[0]) return 2
    if (date > dayKeys[dayKeys.length - 1]) return dayKeys.length + 2
    return dayKeys.indexOf(date) + 2
  }

  let row = 2
  const cells: ReactNode[] = []
  for (const rig of rigs) {
    const rigLanes = lanes(items.filter((i) => i.assetId === rig.assetId))
    const laneCount = Math.max(1, rigLanes.length)
    const start = row
    // Смуги послуг, рядок факту, рядок змін
    const span = laneCount + 2
    const assigned = (date: string) =>
      rig.assignments.some((a) => a.startDate <= date && (!a.endDate || a.endDate >= date))
    cells.push(
      <div
        key={`label-${rig.assetId}`}
        style={{ gridColumn: 1, gridRow: `${start} / span ${span}`, ...cellBorder, padding: '6px 8px', background: '#fafafa' }}
      >
        <Typography.Text strong>{rig.assetCode}</Typography.Text>
        {shifts.serviceLevel(rig.assetId) && (
          <div>
            <ServiceLevelTag level={shifts.serviceLevel(rig.assetId)!} />
          </div>
        )}
        {rig.assetName && (
          <div>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              {rig.assetName}
            </Typography.Text>
          </div>
        )}
      </div>,
    )
    days.forEach((d, i) => {
      const key = dayKeys[i]
      const on = assigned(key)
      const weekend = d.day() === 0 || d.day() === 6
      const clickable = canEdit && on && project.status === 'active'
      cells.push(
        <div
          key={`bg-${rig.assetId}-${key}`}
          data-testid={`plan-cell-${rig.assetCode}-${key}`}
          onClick={clickable ? () => setTarget({ assetId: rig.assetId, startDate: key }) : undefined}
          title={clickable ? t('plan.addHere') : on ? undefined : t('plan.notAssigned')}
          style={{
            gridColumn: i + 2,
            gridRow: `${start} / span ${span}`,
            ...cellBorder,
            background: !on ? '#f0f0f0' : key === today ? '#fffbe6' : weekend ? '#fafafa' : undefined,
            cursor: clickable ? 'pointer' : undefined,
          }}
        />,
      )
      // Зміни одиниці в цей день (колишня дошка змін)
      cells.push(
        <div
          key={`shifts-${rig.assetId}-${key}`}
          style={{ gridColumn: i + 2, gridRow: start + laneCount + 1, zIndex: 2, padding: mode === 'week' ? 4 : 1, minWidth: 0 }}
        >
          {shifts.cell({ assetId: rig.assetId, code: rig.assetCode }, d, mode === 'month')}
        </div>,
      )
      const facts = factsByCell.get(`${rig.assetId}|${key}`) ?? []
      if (facts.length > 0) {
        cells.push(
          <div
            key={`fact-${rig.assetId}-${key}`}
            data-testid={`fact-${rig.assetCode}-${key}`}
            style={{ gridColumn: i + 2, gridRow: start + laneCount, zIndex: 1, padding: '2px 4px', fontSize: 11, lineHeight: 1.3 }}
          >
            {facts.map((f) => (
              <Tooltip key={f.serviceId} title={t('plan.factTooltip', { code: f.serviceCode, hours: (f.minutes / 60).toFixed(1), meters: f.meters })}>
                <div style={{ color: '#595959', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                  ✓ {f.serviceCode}
                  {Number(f.meters) > 0 && ` · ${Number(f.meters)} ${t('plan.metersShort')}`}
                </div>
              </Tooltip>
            ))}
          </div>,
        )
      }
    })
    rigLanes.forEach((lane, laneIndex) =>
      lane.forEach((item) => {
        const status = barStatus(item)
        const colors = STATUS_COLORS[status]
        // Завершені й скасовані (і все — без права планувати): клік відкриває картку послуги для перегляду
        const editable = canEdit && project.status === 'active' && status !== 'completed' && status !== 'cancelled'
        cells.push(
          <Tooltip
            key={`item-${item.id}`}
            title={
              <>
                #{item.taskNumber} {item.taskTitle}
                {item.serviceName ? ` · ${item.serviceName}` : ''}
                <br />
                {dayjs(item.startDate).format('DD.MM')} – {dayjs(item.endDate).format('DD.MM')}
                {item.note && (
                  <>
                    <br />
                    {item.note}
                  </>
                )}
              </>
            }
          >
            <div
              data-testid={`plan-${rig.assetCode}-${item.serviceCode}`}
              data-status={status}
              onClick={editable ? () => setTarget({ item }) : () => setOpenServiceId(item.serviceId)}
              style={{
                gridColumn: `${column(item.startDate)} / ${column(item.endDate) + 1}`,
                gridRow: start + laneIndex,
                zIndex: 2,
                margin: '4px 2px',
                padding: '2px 6px',
                borderRadius: 4,
                border: `1px solid ${colors.border}`,
                borderLeft: `4px solid ${colors.border}`,
                background: colors.background,
                color: status === 'cancelled' ? '#8c8c8c' : undefined,
                textDecoration: status === 'cancelled' ? 'line-through' : undefined,
                fontSize: 12,
                whiteSpace: 'nowrap',
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                cursor: 'pointer',
              }}
            >
              {item.serviceCode}
            </div>
          </Tooltip>,
        )
      }),
    )
    row += span
  }

  return (
    <>
      <Segmented<View>
        value={view}
        onChange={setView}
        style={{ marginBottom: 12 }}
        data-testid="calendar-view"
        options={[
          { value: 'units', label: t('plan.viewUnits') },
          { value: 'people', label: t('plan.viewPeople') },
        ]}
      />
      <Typography.Paragraph type="secondary">{t(view === 'units' ? 'plan.hint' : 'plan.peopleHint')}</Typography.Paragraph>
      <Flex justify="space-between" align="center" wrap gap={8} style={{ marginBottom: 12 }}>
        <Flex gap={8} align="center" wrap>
          <Segmented<Mode>
            value={mode}
            onChange={switchMode}
            options={[
              { value: 'week', label: t('plan.week') },
              { value: 'month', label: t('plan.month') },
            ]}
          />
          <Button icon={<LeftOutlined />} aria-label={t('plan.previous')} onClick={() => move(-1)} />
          <Button onClick={() => setAnchor(mode === 'week' ? monday(dayjs()) : dayjs().startOf('month'))}>
            {t('plan.today')}
          </Button>
          <Button icon={<RightOutlined />} aria-label={t('plan.next')} onClick={() => move(1)} />
          {/* Перейти до дати: тиждень / місяць, що її містить */}
          <span data-testid="plan-goto">
            <DatePicker
              allowClear={false}
              format="DD.MM.YYYY"
              placeholder={t('plan.goTo')}
              value={null as Dayjs | null}
              onChange={(date: Dayjs | null) => date && setAnchor(mode === 'week' ? monday(date) : date.startOf('month'))}
              style={{ width: 150 }}
            />
          </span>
          <Typography.Text strong data-testid="plan-range">
            {from.format('DD.MM.YYYY')} – {to.format('DD.MM.YYYY')}
          </Typography.Text>
          {view === 'units' && plan.isFetching && <Spin size="small" />}
        </Flex>
        {view === 'units' && (
          <Flex gap={8} align="center" wrap>
            <Tag color="orange">{t('plan.legendPlanned')}</Tag>
            <Tag color="green">{t('plan.legendInProgress')}</Tag>
            <Tag color="geekblue">{t('plan.legendCompleted')}</Tag>
            <Tag>{t('plan.legendCancelled')}</Tag>
            <Typography.Text type="secondary">✓ {t('plan.legendFact')}</Typography.Text>
            {shifts.generateButton}
            {canEdit && project.status === 'active' && (
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setTarget({})}>
                {t('plan.add')}
              </Button>
            )}
          </Flex>
        )}
      </Flex>

      {view === 'people' ? (
        <PeopleCalendar project={project} from={from} to={to} days={days} compact={mode === 'month'} />
      ) : (
        <Flex gap={16} align="flex-start" wrap>
          <div style={{ flex: '1 1 640px', minWidth: 0, overflowX: 'auto' }}>
            {plan.isPending ? (
              <Spin />
            ) : rigs.length === 0 ? (
              <Empty description={t('plan.noRigs')} />
            ) : (
              <div
                data-testid="plan-grid"
                style={{
                  display: 'grid',
                  gridTemplateColumns: `140px repeat(${days.length}, ${dayWidth})`,
                  gridAutoRows: 'minmax(30px, auto)',
                  border: '1px solid #f0f0f0',
                  minWidth: 140 + days.length * (mode === 'week' ? 96 : 44),
                }}
              >
                <div style={{ gridColumn: 1, gridRow: 1, ...cellBorder, background: '#fafafa' }} />
                {days.map((d, i) => {
                  const weekend = d.day() === 0 || d.day() === 6
                  return (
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
                        color: weekend ? '#cf1322' : undefined,
                      }}
                    >
                      {mode === 'week' && <div>{t(`plan.weekdays.${d.day()}`)}</div>}
                      <strong>{mode === 'week' ? d.format('DD.MM') : d.format('D')}</strong>
                    </div>
                  )
                })}
                {cells}
              </div>
            )}
          </div>
          <Card size="small" title={t('plan.unplanned')} style={{ flex: '0 1 280px' }}>
            <List
              size="small"
              dataSource={unplanned}
              locale={{ emptyText: t('plan.allPlanned') }}
              renderItem={(s) => (
                <List.Item
                  data-testid={`unplanned-${s.code}`}
                  actions={
                    canEdit && project.status === 'active'
                      ? [
                          <Button key="plan" size="small" type="link" onClick={() => setTarget({ serviceId: s.id })}>
                            {t('plan.schedule')}
                          </Button>,
                        ]
                      : []
                  }
                >
                  <List.Item.Meta
                    title={
                      <Typography.Link onClick={() => setOpenServiceId(s.id)} data-testid={`open-service-${s.code}`}>
                        {s.code}
                      </Typography.Link>
                    }
                    description={
                      <>
                        {s.name && <div>{s.name}</div>}
                        <Tag color={s.status === 'in_progress' ? 'green' : 'orange'}>{t(`services.status.${s.status}`)}</Tag>
                      </>
                    }
                  />
                </List.Item>
              )}
            />
          </Card>
        </Flex>
      )}

      <PlanModal
        project={project}
        rigs={rigs}
        target={target}
        onClose={() => setTarget(undefined)}
        onOpenService={(id) => setOpenServiceId(id)}
        onNewService={(next) => {
          setTarget(undefined)
          setNewService(next)
        }}
      />
      <ServiceFormDrawer
        open={!!newService}
        project={project}
        type={newService?.type}
        editable
        canAssign
        defaults={newService}
        onClose={() => setNewService(undefined)}
      />
      {/* Картка послуги з календаря: лише перегляд, зміни — на вкладці «Послуги» */}
      <ServiceFormDrawer
        open={!!openService}
        project={project}
        type={(serviceTypes.data ?? []).find((x) => x.id === openService?.typeId)}
        service={openService}
        editable={false}
        canAssign={false}
        onClose={() => setOpenServiceId(undefined)}
        onOpenTask={setOpenTaskId}
      />
      <TaskDrawer
        open={!!openTaskId}
        project={project}
        types={taskTypes.data ?? []}
        taskId={openTaskId}
        onClose={() => setOpenTaskId(undefined)}
        onOpenTask={setOpenTaskId}
        onAddChild={() => undefined}
      />
      {view === 'units' && shifts.modals}
    </>
  )
}

const cellBorder: CSSProperties = { borderRight: '1px solid #f0f0f0', borderBottom: '1px solid #f0f0f0' }
