import { PlusOutlined, TeamOutlined } from '@ant-design/icons'
import { App, Button, DatePicker, Flex, Form, Modal, Select, Tag, Tooltip, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { type ReactNode, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { errorMessage } from '../../api/formErrors'
import type { Project, Shift } from '../../api/projects'
import { useGenerateShifts } from '../../api/shiftReports'
import { type WorkShift, useShiftBoard } from '../../api/shifts'
import { CATEGORY_COLORS, type TaskType, useTaskTypes } from '../../api/tasks'
import { localized } from '../../i18n/localized'
import { TaskDrawer } from '../tasks/TaskDrawer'
import type { TaskDrawerState } from '../tasks/ProjectTasksTab'
import { useTaskRights } from '../tasks/taskRights'
import { type NewShiftTarget, NewShiftModal } from './NewShiftModal'
import { ShiftDrawer } from './ShiftDrawer'

const DATE = 'YYYY-MM-DD'

/** Відкриті вікна шару змін (картка зміни, задача, нова зміна, «за період») — рендерити один раз. */
export interface ShiftLayer {
  /** Рівень сервісу робочої одиниці (з дошки змін) */
  serviceLevel: (assetId: string) => string | undefined
  /** Клітинка «одиниця × день»: зміни графіка (наявні — картка, порожні — «+ зміна»); compact — місяць */
  cell: (asset: { assetId: string; code: string }, day: Dayjs, compact: boolean) => ReactNode
  /** «Створити зміни за період» — для менеджера й супервайзера */
  generateButton: ReactNode
  modals: ReactNode
  loading: boolean
}

/**
 * Зміни робочих одиниць за період (колишня вкладка «Зміни», тепер — рядок календаря «Робочі одиниці»).
 * Зміни створює планувальник у момент їх початку; менеджер і супервайзер додають пропущену чи позапланову
 * зміну («+ зміна») і створюють зміни за період.
 */
export function useShiftLayer(project: Project, from: Dayjs, to: Dayjs, enabled: boolean, onGenerated?: (to: Dayjs) => void): ShiftLayer {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const rights = useTaskRights(project)
  const board = useShiftBoard(project.id, from.format(DATE), to.format(DATE), enabled)
  const types = useTaskTypes(true, enabled)
  const [newShift, setNewShift] = useState<NewShiftTarget>()
  const [shiftId, setShiftId] = useState<string>()
  const [taskDrawer, setTaskDrawer] = useState<TaskDrawerState>({ open: false })
  const generate = useGenerateShifts(project.id)
  const [generating, setGenerating] = useState(false)
  const [generateForm] = Form.useForm<{ range: [Dayjs, Dayjs]; assetId?: string }>()

  const typeList = useMemo(() => types.data ?? [], [types.data])
  const typeByCode = useMemo(() => new Map(typeList.map((tt) => [tt.code, tt])), [typeList])

  // Призначення одиниць на проєкт (дні поза ними — без «+ зміна») і рівень сервісу
  const ranges = useMemo(() => {
    const map = new Map<string, { start: string; end?: string }[]>()
    for (const a of board.data?.assets ?? []) {
      map.set(a.assetId, [...(map.get(a.assetId) ?? []), { start: a.startDate, end: a.endDate ?? undefined }])
    }
    return map
  }, [board.data])
  const levels = useMemo(() => new Map((board.data?.assets ?? []).map((a) => [a.assetId, a.serviceLevel])), [board.data])
  const assetOptions = useMemo(
    () => [...new Map((board.data?.assets ?? []).map((a) => [a.assetId, a.code])).entries()].map(([value, label]) => ({ value, label })),
    [board.data],
  )

  // Зміни графіка + коди, що трапились у змінах періоду
  const shiftColumns: Shift[] = useMemo(() => {
    const list = [...(board.data?.scheduleShifts ?? [])]
    for (const s of board.data?.shifts ?? []) {
      if (!list.some((x) => x.code === s.shiftCode)) {
        list.push({ code: s.shiftCode, name: s.shiftName, start: '', durationMinutes: s.durationMinutes })
      }
    }
    return list
  }, [board.data])

  const shiftsByKey = useMemo(() => {
    const map = new Map<string, WorkShift>()
    for (const s of board.data?.shifts ?? []) map.set(`${s.assetId}|${s.date}|${s.shiftCode}`, s)
    return map
  }, [board.data])

  const taskColor = (status: string, category: string, typeCode: string) => {
    const type: TaskType | undefined = typeByCode.get(typeCode)
    const def = type?.statuses.find((s) => s.code === status)
    const color = def?.color && def.color !== 'default' ? def.color : CATEGORY_COLORS[category as keyof typeof CATEGORY_COLORS]
    return { color, label: localized(def?.label, lang) || status }
  }

  const onAssignment = (assetId: string, date: string) =>
    (ranges.get(assetId) ?? []).some((r) => r.start <= date && (!r.end || r.end >= date))

  const shiftCell = (asset: { assetId: string; code: string }, day: Dayjs, shift: Shift, compact: boolean) => {
    const date = day.format(DATE)
    const existing = shiftsByKey.get(`${asset.assetId}|${date}|${shift.code}`)
    if (existing) {
      const lead = existing.crew.find((c) => c.lead)
      const report = existing.tasks.find((task) => task.typeCode === 'shift_report') ?? existing.tasks[0]
      const status = report ? taskColor(report.status, report.statusCategory, report.typeCode) : undefined
      const details = [shift.name, lead?.fullName, status?.label].filter(Boolean).join(' · ')
      return (
        <Tooltip key={shift.code} title={compact ? details : undefined}>
          <Button
            data-testid={`shift-${asset.code}-${date}-${shift.code}`}
            size="small"
            block
            type={existing.state === 'running' ? 'primary' : 'default'}
            ghost={existing.state === 'running'}
            onClick={() => setShiftId(existing.id)}
            style={{ height: 'auto', padding: compact ? '0 2px' : '2px 6px', textAlign: 'left', minWidth: 0 }}
          >
            {compact ? (
              <Flex vertical align="center" style={{ width: '100%', overflow: 'hidden' }}>
                <Typography.Text strong style={{ fontSize: 11 }}>
                  {shift.name.slice(0, 1)}
                </Typography.Text>
                {status && <Tag color={status.color} style={{ margin: 0, width: 10, height: 6, padding: 0 }} />}
                {/* Відповідальний — у підказці; текст лишається для пошуку й читачів екрана */}
                <span style={{ position: 'absolute', width: 1, height: 1, overflow: 'hidden', clip: 'rect(0 0 0 0)' }}>
                  {lead?.fullName}
                </span>
              </Flex>
            ) : (
              <Flex vertical gap={2} style={{ width: '100%' }}>
                <Flex justify="space-between" gap={4}>
                  <Typography.Text strong style={{ fontSize: 12 }}>
                    {shift.name}
                  </Typography.Text>
                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                    <TeamOutlined /> {existing.crew.length}
                  </Typography.Text>
                </Flex>
                {lead && (
                  <Typography.Text ellipsis style={{ fontSize: 12, maxWidth: 140 }}>
                    {lead.fullName}
                  </Typography.Text>
                )}
                {status && (
                  <Tag color={status.color} style={{ marginInlineEnd: 0 }}>
                    {status.label}
                  </Tag>
                )}
              </Flex>
            )}
          </Button>
        </Tooltip>
      )
    }
    if (!rights.full || !onAssignment(asset.assetId, date) || date > dayjs().add(1, 'day').format(DATE)) {
      return null
    }
    return (
      <Tooltip key={shift.code} title={t('shifts.addManual')}>
        <Button
          data-testid={`shift-new-${asset.code}-${date}-${shift.code}`}
          size="small"
          block
          type="dashed"
          icon={compact ? undefined : <PlusOutlined />}
          style={compact ? { padding: 0, minWidth: 0, fontSize: 11 } : undefined}
          onClick={() =>
            setNewShift({ assetId: asset.assetId, assetCode: asset.code, date, shiftCode: shift.code, shiftName: shift.name })
          }
        >
          {compact ? `+${shift.name.slice(0, 1)}` : shift.name}
        </Button>
      </Tooltip>
    )
  }

  const cell = (asset: { assetId: string; code: string }, day: Dayjs, compact: boolean) => (
    <Flex vertical gap={compact ? 2 : 4}>
      {shiftColumns.map((shift) => shiftCell(asset, day, shift, compact))}
    </Flex>
  )

  const generateButton = rights.full ? (
    <Button
      icon={<PlusOutlined />}
      onClick={() => {
        generateForm.resetFields()
        setGenerating(true)
      }}
    >
      {t('shifts.generate')}
    </Button>
  ) : null

  const modals = (
    <>
      <ShiftDrawer
        project={project}
        shiftId={shiftId}
        types={typeList}
        canEdit={rights.full}
        onClose={() => setShiftId(undefined)}
        onOpenTask={(id) => setTaskDrawer({ open: true, taskId: id })}
      />
      <TaskDrawer
        open={taskDrawer.open}
        project={project}
        types={typeList}
        taskId={taskDrawer.taskId}
        newType={taskDrawer.newType}
        parentId={taskDrawer.parentId}
        onClose={() => setTaskDrawer({ open: false })}
        onOpenTask={(id) => setTaskDrawer({ open: true, taskId: id })}
        onAddChild={(parent, childType) => setTaskDrawer({ open: true, parentId: parent.id, newType: childType })}
      />
      <NewShiftModal project={project} target={newShift} onClose={() => setNewShift(undefined)} onCreated={(s) => setShiftId(s.id)} />
      <Modal
        open={generating}
        title={t('shifts.generate')}
        onCancel={() => setGenerating(false)}
        onOk={() => generateForm.submit()}
        okText={t('shifts.generateOk')}
        cancelText={t('common.cancel')}
        confirmLoading={generate.isPending}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">{t('shifts.generateHint')}</Typography.Paragraph>
        <Form
          form={generateForm}
          layout="vertical"
          onFinish={(v) =>
            generate.mutate(
              { from: v.range[0].format(DATE), to: v.range[1].format(DATE), assetId: v.assetId },
              {
                onSuccess: (r) => {
                  message.success(t('shifts.generated', { count: r.created }))
                  setGenerating(false)
                  onGenerated?.(v.range[1])
                },
                onError: (e) => message.error(errorMessage(e, t)),
              },
            )
          }
        >
          <Form.Item name="range" label={t('shifts.period')} rules={[{ required: true, message: t('validation.required') }]}>
            <DatePicker.RangePicker
              format="DD.MM.YYYY"
              disabledDate={(d) => d.isAfter(dayjs(), 'day') || d.isBefore(dayjs(project.startDate), 'day')}
            />
          </Form.Item>
          <Form.Item name="assetId" label={t('shifts.equipment')}>
            <Select allowClear placeholder={t('shifts.allEquipment')} options={assetOptions} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  )

  return {
    serviceLevel: (assetId) => levels.get(assetId),
    cell,
    generateButton,
    modals,
    loading: board.isPending,
  }
}
