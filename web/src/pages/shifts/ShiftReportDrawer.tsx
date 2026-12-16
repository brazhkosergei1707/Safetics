import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import {
  Alert,
  App,
  Button,
  Checkbox,
  Descriptions,
  Divider,
  Drawer,
  Flex,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Select,
  Spin,
  Statistic,
  Tag,
  Typography,
} from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import timezone from 'dayjs/plugin/timezone'
import utc from 'dayjs/plugin/utc'
import { useEffect, useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import type { Project } from '../../api/projects'
import { useActivityCodes, useConsumableItems } from '../../api/reportCatalogs'
import { useProjectServices, useServiceTypes } from '../../api/services'
import {
  type ReportIssue,
  type ReportSerials,
  type ShiftReport,
  useReportSerials,
  useSaveShiftReport,
  useShiftReport,
  useShiftReportAction,
} from '../../api/shiftReports'
import { localized } from '../../i18n/localized'
import { ReportHistory } from '../review/ReportHistory'
import { REPORT_STATUS_COLORS } from '../review/reportStatus'
import { intervalText, type TimeRow, timeRowsFromReport, timeRowsToRequest } from './timeLog'
import { TimeLogFields } from './TimeLogFields'
import { hasPermission, useSession } from '../../api/auth'
import { useWorkShift } from '../../api/shifts'
import { ReportItemsSection } from '../items/ReportItemsSection'
import { type ReportItemEntry, entriesFromReport, entriesToRequest } from '../items/reportItems'
import { unitLabel } from './volume'
import { VolumeTotals } from './VolumeTotals'

dayjs.extend(utc)
dayjs.extend(timezone)

interface QuantityRow {
  serviceId?: string
  quantity?: number
  comment?: string
}

interface ConsumableRow {
  itemId?: string
  quantity?: number
  comment?: string
}

interface MeterRow {
  assetId: string
  assetCode: string
  startValue?: number
  endValue?: number
}

interface FormValues {
  times: TimeRow[]
  quantities: QuantityRow[]
  consumables: ConsumableRow[]
  meters: MeterRow[]
  notes?: string
  serials?: SerialRow[]
}

interface SerialRow {
  action: 'install' | 'remove'
  unitId?: string
  writeOff?: boolean
  comment?: string
}

interface Props {
  project: Project
  shiftId?: string
  title?: string
  onClose: () => void
}

/** Хвилини доби (за часовим поясом проєкту) → хвилини від початку зміни. */
function clockToOffset(value: Dayjs, startClock: number, duration: number, isEnd: boolean) {
  const minute = value.hour() * 60 + value.minute()
  const offset = (minute - startClock + 1440) % 1440
  return isEnd && offset === 0 ? Math.min(duration, 1440) : offset
}

/** Змінний рапорт: журнал часу з інтервалами буріння, обсяги, витрати, лічильники, підсумки й перевірки. */
export function ShiftReportDrawer({ project, shiftId, title, onClose }: Props) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [form] = Form.useForm<FormValues>()
  const report = useShiftReport(shiftId)
  const serialData = useReportSerials(shiftId).data
  const codes = useActivityCodes(false, !!shiftId)
  const items = useConsumableItems(false, !!shiftId)
  const services = useProjectServices(project.id)
  const serviceTypes = useServiceTypes(true)
  const save = useSaveShiftReport()
  const action = useShiftReportAction()
  const data = report.data
  const editable = !!data?.canEdit
  const [returning, setReturning] = useState(false)
  const { data: session } = useSession()
  const showItems = hasPermission(session, 'item.view')
  const shift = useWorkShift(showItems ? shiftId : undefined)
  const [reportItems, setReportItems] = useState<ReportItemEntry[]>([])
  const [returnForm] = Form.useForm<{ comment: string }>()

  const start = data ? dayjs(data.startsAt).tz(project.timeZone) : undefined
  const startClock = start ? start.hour() * 60 + start.minute() : 0
  const offsetToClock = (offset: number) => (start ? start.add(offset, 'minute') : dayjs())
  const clock = (offset: number) => offsetToClock(offset).format('HH:mm')

  useEffect(() => {
    if (!data) return
    form.resetFields()
    form.setFieldsValue(toForm(data))
    setReportItems(entriesFromReport(data.items))
    // toForm залежить лише від data і часу початку
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data, form])
  // «Заміна інструменту» — окремий запит: рядки в форму, коли прийшли
  useEffect(() => {
    if (!serialData) return
    form.setFieldValue(
      'serials',
      serialData.rows.map((x) => ({ action: x.action, unitId: x.unitId, writeOff: x.writeOff, comment: x.comment ?? undefined })),
    )
  }, [serialData, form])

  function toForm(r: ShiftReport): FormValues {
    const isNew = r.status === 'new'
    return {
      notes: r.notes ?? undefined,
      times: isNew
        ? [{ from: offsetToClock(0) }]
        : timeRowsFromReport(r.times, offsetToClock).map((row, i) => ({
            ...row,
            consumables: r.consumables
              .filter((x) => x.timeIndex === i)
              .map((x) => ({ itemId: x.itemId, quantity: x.quantity, comment: x.comment ?? undefined })),
          })),
      quantities: r.quantities.map((x) => ({ serviceId: x.serviceId, quantity: x.quantity, comment: x.comment ?? undefined })),
      consumables: r.consumables
        .filter((x) => x.timeIndex == null)
        .map((x) => ({ itemId: x.itemId, quantity: x.quantity, comment: x.comment ?? undefined })),
      meters: r.meters.map((m) => ({
        assetId: m.assetId,
        assetCode: m.assetCode,
        startValue: m.startValue ?? undefined,
        endValue: m.endValue ?? undefined,
      })),
    }
  }

  const unitByType = useMemo(
    () => new Map((serviceTypes.data ?? []).map((st) => [st.id, st.unit ?? undefined])),
    [serviceTypes.data],
  )
  const openServices = (services.data ?? []).filter((s) => s.status === 'planned' || s.status === 'in_progress')
  const quantityServices = openServices.filter((s) => unitByType.get(s.typeId) !== 'm')
  const serviceOptions = (list: typeof openServices, current: string[]) => {
    const ids = new Set(list.map((s) => s.id))
    const extra = (services.data ?? []).filter((s) => current.includes(s.id) && !ids.has(s.id))
    return [...list, ...extra].map((s) => ({ value: s.id, label: s.code }))
  }
  const values = Form.useWatch([], form) as FormValues | undefined
  const usedServices = (values?.quantities ?? []).map((r) => r?.serviceId ?? '')
  const drillingCodes = new Set((codes.data ?? []).filter((c) => c.drilling).map((c) => c.id))
  const quantityCodes = new Set((codes.data ?? []).filter((c) => c.volumeKind === 'quantity').map((c) => c.id))
  const legacyIntervals = (data?.intervals ?? []).filter((x) => !x.linked)
  const itemById = new Map((items.data ?? []).map((i) => [i.id, i]))
  // Прив'язані до кодів операцій — під рядками журналу; загальні — у розділі «Витрати»
  // Серійні (коронки, розширювачі) — не витрата, а заміна номера
  const codeItems = (items.data ?? []).filter((i) => i.activityCodeIds.length > 0 && !i.serialTracked)
  const generalItems = (items.data ?? []).filter((i) => i.activityCodeIds.length === 0 && !i.serialTracked)
  const billableCodes = new Set((codes.data ?? []).filter((c) => c.billable).map((c) => c.id))

  const toBody = (v: FormValues) => ({
    notes: v.notes,
    version: data?.version ?? 0,
    times: timeRowsToRequest(
      v.times,
      drillingCodes,
      (value, isEnd) => clockToOffset(value, startClock, data!.durationMinutes, isEnd),
      quantityCodes,
    ),
    quantities: (v.quantities ?? [])
      .filter((x) => x.serviceId && x.quantity != null)
      .map((x) => ({ serviceId: x.serviceId!, quantity: x.quantity!, comment: x.comment })),
    consumables: [
      // Під рядками — індекс серед заповнених рядків (як у запиті журналу)
      ...(v.times ?? [])
        .filter((x) => x?.from && x?.to && x?.activityCodeId)
        .flatMap((row, timeIndex) =>
          (row.consumables ?? [])
            .filter((x) => x?.itemId && x?.quantity != null)
            .map((x) => ({ itemId: x.itemId!, quantity: x.quantity!, comment: x.comment, timeIndex })),
        ),
      ...(v.consumables ?? [])
        .filter((x) => x.itemId && x.quantity != null)
        .map((x) => ({ itemId: x.itemId!, quantity: x.quantity!, comment: x.comment })),
    ],
    meters: (v.meters ?? [])
      .filter((m) => m.startValue != null && m.endValue != null)
      .map((m) => ({ assetId: m.assetId, startValue: m.startValue!, endValue: m.endValue! })),
    items: showItems ? entriesToRequest(reportItems) : undefined,
    serials: serialData
      ? (v.serials ?? [])
          .filter((x) => x?.unitId)
          .map((x) => ({ action: x.action, unitId: x.unitId!, writeOff: x.action === 'remove' && !!x.writeOff, comment: x.comment }))
      : undefined,
  })

  /** Помилки витрат з сервера (consumables[k] — спершу під рядками, далі розділ) → поля форми. */
  const consumableRename = (v: FormValues) => {
    const paths: string[] = []
    ;(v.times ?? []).forEach((row, formRow) => {
      if (!(row?.from && row?.to && row?.activityCodeId)) return
      ;(row.consumables ?? []).forEach((x, j) => {
        if (x?.itemId && x?.quantity != null) paths.push(`times[${formRow}].consumables[${j}]`)
      })
    })
    ;(v.consumables ?? []).forEach((x, j) => {
      if (x.itemId && x.quantity != null) paths.push(`consumables[${j}]`)
    })
    const rename: Record<string, string> = {}
    paths.forEach((path, k) => {
      for (const key of ['itemId', 'quantity', 'timeIndex']) rename[`consumables[${k}].${key}`] = `${path}.${key === 'timeIndex' ? 'itemId' : key}`
    })
    return rename
  }

  const onSave = (v: FormValues) => {
    if (!shiftId) return
    save.mutate(
      { shiftId, body: toBody(v) },
      {
        onSuccess: () => message.success(t('common.saved')),
        onError: (error) => {
          if (!applyFieldErrors(form, error, t, consumableRename(v))) message.error(errorMessage(error, t))
        },
      },
    )
  }

  const DONE_MESSAGES = {
    submit: 'reports.submitted',
    agree: 'review.agreed',
    reopen: 'reports.reopened',
    approve: 'reports.approvedMessage',
    return: 'reports.returnedMessage',
  } as const
  const run = (kind: keyof typeof DONE_MESSAGES, comment?: string) =>
    shiftId &&
    data &&
    action.mutate(
      { shiftId, action: kind, version: data.version, comment },
      {
        onSuccess: () => {
          message.success(t(DONE_MESSAGES[kind]))
          setReturning(false)
        },
        onError: (e) => message.error(errorMessage(e, t)),
      },
    )

  const issueText = (issue: ReportIssue) => {
    const p = { ...issue.params }
    if (['time_gap', 'time_overlap', 'drilling_without_interval', 'volume_without_value'].includes(issue.code)) {
      p.from = clock(Number(p.from))
      p.to = clock(Number(p.to))
    }
    if (issue.code === 'over_contract') p.unit = unitLabel(t, p.unit)
    if (issue.code === 'time_total') {
      p.expected = String(Number(p.expected) / 60)
      p.actual = String(Math.round((Number(p.actual) / 60) * 100) / 100)
    }
    return t(`reports.issues.${issue.code}`, p)
  }

  // Підсумок годин під час введення: з рядків форми, оплачуваність — з довідника кодів
  const liveTotals = () => {
    if (!data || !editable) return data?.totals
    let billableMinutes = 0
    let nonBillableMinutes = 0
    for (const row of timeRowsToRequest(values?.times, new Set(), (value, isEnd) =>
      clockToOffset(value, startClock, data.durationMinutes, isEnd),
    )) {
      const minutes = Math.max(0, row.endMinute - row.startMinute)
      if (billableCodes.has(row.activityCodeId)) billableMinutes += minutes
      else nonBillableMinutes += minutes
    }
    return { ...data.totals, billableMinutes, nonBillableMinutes }
  }
  const totals = liveTotals()

  // Рядки журналу для прив'язки елементів: індекс — серед заповнених рядків (як у запиті)
  const codeById = new Map((codes.data ?? []).map((c) => [c.id, c]))
  const itemRows = (values?.times ?? [])
    .filter((x) => x?.from && x?.to && x?.activityCodeId)
    .map((x, i) => ({
      value: i,
      label: `${x.from!.format('HH:mm')}–${x.to!.format('HH:mm')} · ${codeById.get(x.activityCodeId!)?.code ?? ''}`,
    }))
  const itemCounts = new Map<number, number>()
  for (const e of reportItems) if (e.timeIndex != null) itemCounts.set(e.timeIndex, (itemCounts.get(e.timeIndex) ?? 0) + 1)

  const hours = (minutes: number) => `${Math.round((minutes / 60) * 100) / 100} ${t('projects.hoursShort')}`
  const required = [{ required: true, message: t('validation.required') }]

  return (
    <Drawer
      open={!!shiftId}
      onClose={onClose}
      size={1100}
      destroyOnHidden
      title={
        <Flex gap={8} align="center">
          {t('reports.title')}
          {title && <Typography.Text type="secondary">{title}</Typography.Text>}
          {data && <Tag color={REPORT_STATUS_COLORS[data.status]}>{t(`reports.status.${data.status}`)}</Tag>}
        </Flex>
      }
      footer={
        data && (
          <Flex justify="flex-end" gap={8}>
            <Button onClick={onClose}>{t('common.cancel')}</Button>
            {data.canApprove && (
              <>
                <Button
                  danger
                  loading={action.isPending}
                  onClick={() => {
                    returnForm.resetFields()
                    setReturning(true)
                  }}
                >
                  {t('review.return')}
                </Button>
                <Popconfirm title={t('reports.approveConfirm')} onConfirm={() => run('approve')}>
                  <Button type="primary" loading={action.isPending}>
                    {t('reports.approve')}
                  </Button>
                </Popconfirm>
              </>
            )}
            {data.canAgree && (
              <Popconfirm title={t('review.agreeConfirm')} onConfirm={() => run('agree')}>
                <Button type="primary" ghost loading={action.isPending}>
                  {t('review.agree')}
                </Button>
              </Popconfirm>
            )}
            {data.canReopen && (
              <Popconfirm title={t('reports.reopenConfirm')} onConfirm={() => run('reopen')}>
                <Button loading={action.isPending}>{t('reports.reopen')}</Button>
              </Popconfirm>
            )}
            {editable && (
              <>
                <Button loading={save.isPending} onClick={() => form.submit()}>
                  {t('reports.saveDraft')}
                </Button>
                <Popconfirm
                  title={t('reports.submitConfirm')}
                  disabled={data.status === 'new' || data.errors.length > 0}
                  onConfirm={() => run('submit')}
                >
                  <Button
                    type="primary"
                    disabled={data.status === 'new' || data.errors.length > 0}
                    loading={action.isPending}
                    title={data.status === 'new' ? t('reports.saveFirst') : undefined}
                  >
                    {t('reports.submit')}
                  </Button>
                </Popconfirm>
              </>
            )}
          </Flex>
        )
      }
    >
      {!data ? (
        <Spin />
      ) : (
        <Form<FormValues> form={form} onFinish={onSave} disabled={!editable} layout="vertical" requiredMark={false}>
          <ReportHistory report={data} clock={clock} />
          <Descriptions
            size="small"
            column={3}
            items={[
              { label: t('reports.shiftTime'), children: `${clock(0)} – ${clock(data.durationMinutes)} (${hours(data.durationMinutes)})` },
              { label: t('reports.billable'), children: <span data-testid="report-billable">{hours(totals!.billableMinutes)}</span> },
              { label: t('reports.nonBillable'), children: <span data-testid="report-non-billable">{hours(totals!.nonBillableMinutes)}</span> },
              ...(data.submittedAt
                ? [{ label: t('reports.submittedBy'), children: `${data.submittedByName ?? ''} · ${dayjs(data.submittedAt).format('DD.MM HH:mm')}` }]
                : []),
              ...(data.approverName
                ? [{ label: t('reports.approver'), children: <span data-testid="report-approver">{data.approverName}</span> }]
                : []),
            ]}
          />
          {data.status !== 'new' && data.errors.length > 0 && (
            <Alert
              type="error"
              showIcon
              style={{ marginTop: 12 }}
              title={t('reports.errorsTitle')}
              description={
                <ul style={{ margin: 0, paddingInlineStart: 18 }}>
                  {data.errors.map((e, i) => (
                    <li key={i}>{issueText(e)}</li>
                  ))}
                </ul>
              }
            />
          )}
          {data.warnings.length > 0 && (
            <Alert
              type="warning"
              showIcon
              style={{ marginTop: 12 }}
              title={t('reports.warningsTitle')}
              description={
                <ul style={{ margin: 0, paddingInlineStart: 18 }}>
                  {data.warnings.map((e, i) => (
                    <li key={i}>{issueText(e)}</li>
                  ))}
                </ul>
              }
            />
          )}

          <Divider titlePlacement="start">{t('reports.timeLog')}</Divider>
          {editable && data.activityCodeIds.length === 0 && (
            <Alert type="warning" showIcon style={{ marginBottom: 12 }} title={t('projectCodes.emptyInReport')} />
          )}
          <TimeLogFields
            form={form}
            // Лише коди проєкту (+ уже збережені в рапорті)
            codes={(codes.data ?? []).filter((c) => data.activityCodeIds.includes(c.id))}
            taskOptions={data.taskOptions}
            prefill={data.prefill}
            editable={editable}
            firstFrom={() => offsetToClock(0)}
            itemCounts={itemCounts}
            rowItems={codeItems}
          />
          {legacyIntervals.length > 0 && (
            <Alert
              type="warning"
              showIcon
              style={{ marginTop: 12 }}
              title={t('reports.legacyIntervalsTitle')}
              description={
                <>
                  {editable && <Typography.Paragraph>{t('reports.legacyIntervalsHint')}</Typography.Paragraph>}
                  <ul style={{ margin: 0, paddingInlineStart: 18 }}>
                    {legacyIntervals.map((x, i) => (
                      <li key={i}>
                        {x.serviceCode}: {intervalText(x, t)}
                      </li>
                    ))}
                  </ul>
                </>
              }
            />
          )}
          {(data.totals.meters > 0 || drillingCodes.size > 0) && (
            <Flex gap={32} style={{ marginTop: 12 }}>
              <Statistic title={t('reports.meters')} value={data.totals.meters} suffix="m" />
              {/* Керн — лише коли хоч один код буріння має поле «Керн» (буріння на воду — без керну) */}
              {(Number(data.totals.coreLength) > 0 ||
                (codes.data ?? []).some((c) => drillingCodes.has(c.id) && c.lineFields.some((f) => f.key === 'coreLength'))) && (
                <>
                  <Statistic title={t('reports.core')} value={data.totals.coreLength} suffix="m" />
                  <Statistic title={t('reports.recovery')} value={data.totals.recovery ?? '—'} suffix={data.totals.recovery != null ? '%' : undefined} />
                </>
              )}
            </Flex>
          )}
          <VolumeTotals volumes={data.totals.volumes} />

          {(quantityServices.length > 0 || data.quantities.length > 0) && (
            <>
              <Divider titlePlacement="start">{t('reports.quantities')}</Divider>
              <Form.List name="quantities">
                {(fields, { add, remove }) => (
                  <>
                    {fields.map((field) => {
                      const service = (services.data ?? []).find((s) => s.id === values?.quantities?.[field.name]?.serviceId)
                      const unit = service ? unitByType.get(service.typeId) : undefined
                      return (
                        <Flex key={field.key} gap={8} align="start">
                          <Form.Item name={[field.name, 'serviceId']} rules={required} style={{ marginBottom: 8, width: 200 }}>
                            <Select placeholder={t('reports.service')} options={serviceOptions(quantityServices, usedServices)} />
                          </Form.Item>
                          <Form.Item name={[field.name, 'quantity']} rules={required} style={{ marginBottom: 8 }}>
                            <InputNumber min={0} step={0.1} decimalSeparator="," suffix={unit ? t(`serviceTypes.units.${unit}`) : undefined} style={{ width: 160 }} />
                          </Form.Item>
                          <Form.Item name={[field.name, 'comment']} style={{ marginBottom: 8, flex: 1 }}>
                            <Input placeholder={t('reports.comment')} />
                          </Form.Item>
                          {editable && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
                        </Flex>
                      )
                    })}
                    {editable && (
                      <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({})}>
                        {t('reports.addQuantity')}
                      </Button>
                    )}
                  </>
                )}
              </Form.List>
            </>
          )}

          <Divider titlePlacement="start">{t('reports.consumables')}</Divider>
          {editable && codeItems.length > 0 && (
            <Typography.Paragraph type="secondary">{t('reports.consumablesHint')}</Typography.Paragraph>
          )}
          <Form.List name="consumables">
            {(fields, { add, remove }) => (
              <>
                {fields.map((field) => {
                  const item = itemById.get(values?.consumables?.[field.name]?.itemId ?? '')
                  return (
                    <Flex key={field.key} gap={8} align="start">
                      <Form.Item name={[field.name, 'itemId']} rules={required} style={{ marginBottom: 8, width: 280 }}>
                        <Select
                          showSearch={{ optionFilterProp: 'label' }}
                          placeholder={t('reports.item')}
                          options={[
                            ...generalItems,
                            // Уже внесена позиція, яку потім прив'язали до коду, лишається у виборі (сервер підкаже)
                            ...(item && item.activityCodeIds.length > 0 ? [item] : []),
                          ].map((i) => ({ value: i.id, label: localized(i.name, lang) }))}
                        />
                      </Form.Item>
                      <Form.Item name={[field.name, 'quantity']} rules={required} style={{ marginBottom: 8 }}>
                        <InputNumber min={0} step={1} decimalSeparator="," suffix={item?.unit} style={{ width: 140 }} />
                      </Form.Item>
                      <Form.Item name={[field.name, 'comment']} style={{ marginBottom: 8, flex: 1 }}>
                        <Input placeholder={t('reports.comment')} />
                      </Form.Item>
                      {editable && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
                    </Flex>
                  )
                })}
                {editable && (
                  <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({})}>
                    {t('reports.addConsumable')}
                  </Button>
                )}
              </>
            )}
          </Form.List>

          {serialData && (serialData.rows.length > 0 || (editable && serialData.installed.length + serialData.available.length > 0)) && (
            <ReportSerialsSection data={serialData} editable={editable} values={values?.serials} />
          )}

          {data.meters.length > 0 && (
            <>
              <Divider titlePlacement="start">{t('reports.meterReadings')}</Divider>
              <Form.List name="meters">
                {(fields) =>
                  fields.map((field) => (
                    <Flex key={field.key} gap={8} align="start">
                      <Typography.Text strong style={{ width: 140, lineHeight: '32px' }}>
                        {data.meters[field.name]?.assetCode}
                      </Typography.Text>
                      <Form.Item name={[field.name, 'assetId']} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item name={[field.name, 'startValue']} style={{ marginBottom: 8 }}>
                        <InputNumber min={0} step={0.1} decimalSeparator="," placeholder={t('reports.meterStart')} suffix={t('projects.hoursShort')} style={{ width: 160 }} />
                      </Form.Item>
                      <Form.Item name={[field.name, 'endValue']} style={{ marginBottom: 8 }}>
                        <InputNumber min={0} step={0.1} decimalSeparator="," placeholder={t('reports.meterEnd')} suffix={t('projects.hoursShort')} style={{ width: 160 }} />
                      </Form.Item>
                    </Flex>
                  ))
                }
              </Form.List>
            </>
          )}

          {showItems && (
            <ReportItemsSection
              projectId={project.id}
              value={reportItems}
              onChange={setReportItems}
              editable={editable}
              rows={itemRows}
              people={(shift.data?.crew ?? []).map((c) => ({ value: c.personnelId, label: c.fullName }))}
              services={openServices.map((x) => ({ value: x.id, label: x.code }))}
            />
          )}

          <Divider titlePlacement="start">{t('reports.notes')}</Divider>
          <Form.Item name="notes">
            <Input.TextArea rows={3} />
          </Form.Item>

          {data.totals.byCode.length > 0 && (
            <>
              <Divider titlePlacement="start">{t('reports.byCode')}</Divider>
              <Flex gap={8} wrap>
                {data.totals.byCode.map((c) => (
                  <Tag key={c.activityCode} color={c.billable ? 'green' : undefined}>
                    {c.activityCode} · {localized(c.name, lang)}: {hours(c.minutes)}
                  </Tag>
                ))}
              </Flex>
            </>
          )}
        </Form>
      )}
      <Modal
        open={returning}
        title={t('tasks.returnTitle')}
        okText={t('review.return')}
        okButtonProps={{ danger: true, loading: action.isPending }}
        onOk={() => returnForm.submit()}
        onCancel={() => setReturning(false)}
        destroyOnHidden
      >
        <Form form={returnForm} layout="vertical" onFinish={(v) => run('return', v.comment)}>
          <Form.Item
            name="comment"
            label={t('review.comment')}
            extra={t('review.returnHint')}
            rules={[{ required: true, whitespace: true, message: t('validation.required') }]}
          >
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </Drawer>
  )
}

/**
 * «Заміна інструменту»: «Зняв № …» (на склад проєкту або знос) і «Встановив № …» зі складу проєкту. Діє, коли
 * рапорт подано; повернення в чернетку — відкат.
 */
function ReportSerialsSection({ data, editable, values }: { data: ReportSerials; editable: boolean; values?: SerialRow[] }) {
  const { t, i18n } = useTranslation()
  const label = (o: { serialNo: string; itemName: Record<string, string>; place?: string | null }) =>
    `${o.serialNo} · ${localized(o.itemName, i18n.language)}${o.place ? ` (${o.place})` : ''}`
  // Уже збережені номери лишаються у виборі, навіть коли їх уже немає серед доступних
  const saved = data.rows.map((x) => ({ value: x.unitId, label: label({ serialNo: x.serialNo, itemName: x.itemName }) }))
  const options = (list: ReportSerials['installed']) => {
    const ids = new Set(list.map((o) => o.id))
    return [...list.map((o) => ({ value: o.id, label: label(o) })), ...saved.filter((o) => !ids.has(o.value))]
  }
  return (
    <>
      <Divider titlePlacement="start">{t('reports.serials')}</Divider>
      <Typography.Paragraph type="secondary">{data.applied ? t('reports.serialsApplied') : t('reports.serialsHint')}</Typography.Paragraph>
      <Form.List name="serials">
        {(fields, { add, remove }) => (
          <>
            {fields.map((field) => {
              const row = values?.[field.name]
              const removing = row?.action !== 'install'
              return (
                <Flex key={field.key} gap={8} align="start" wrap data-testid="report-serial-row">
                  <Form.Item name={[field.name, 'action']} style={{ marginBottom: 8 }}>
                    <Select
                      style={{ width: 140 }}
                      options={[
                        { value: 'remove', label: t('reports.serialRemove') },
                        { value: 'install', label: t('reports.serialInstall') },
                      ]}
                    />
                  </Form.Item>
                  <Form.Item
                    name={[field.name, 'unitId']}
                    rules={[{ required: true, message: t('validation.required') }]}
                    style={{ marginBottom: 8, width: 300 }}
                  >
                    <Select
                      showSearch={{ optionFilterProp: 'label' }}
                      placeholder={t('stock.serialNo')}
                      options={options(removing ? data.installed : data.available)}
                    />
                  </Form.Item>
                  {removing && (
                    <Form.Item name={[field.name, 'writeOff']} valuePropName="checked" style={{ marginBottom: 8 }}>
                      <Checkbox>{t('reports.serialWornOut')}</Checkbox>
                    </Form.Item>
                  )}
                  <Form.Item
                    name={[field.name, 'comment']}
                    rules={removing && row?.writeOff ? [{ required: true, message: t('validation.required') }] : undefined}
                    style={{ marginBottom: 8, flex: 1, minWidth: 160 }}
                  >
                    <Input placeholder={removing && row?.writeOff ? t('stock.reason') : t('reports.comment')} />
                  </Form.Item>
                  {editable && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
                </Flex>
              )
            })}
            {editable && (
              <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ action: 'remove' })}>
                {t('reports.addSerial')}
              </Button>
            )}
          </>
        )}
      </Form.List>
    </>
  )
}
