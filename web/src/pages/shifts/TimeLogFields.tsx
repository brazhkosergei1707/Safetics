import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { AutoComplete, Button, Checkbox, Flex, Form, type FormInstance, Input, InputNumber, Select, TimePicker, Typography } from 'antd'
import type { Dayjs } from 'dayjs'
import { useTranslation } from 'react-i18next'
import type { ActivityCode, ConsumableItem } from '../../api/reportCatalogs'
import type { Schemas } from '../../api/client'
import { localized } from '../../i18n/localized'
import type { TimeRow } from './timeLog'
import { fitsUnit, unitLabel } from './volume'

const CORE_SIZES = ['AQ', 'BQ', 'NQ', 'HQ', 'PQ', 'RC'].map((value) => ({ value }))

type TaskOption = Schemas['ReportTaskOption']
type IntervalStart = Schemas['IntervalStart']
type FieldDefinition = Schemas['FieldDefinition']

/** Поля інтервалу з окремими полями вводу (типорозмір, керн) — не дублюються серед полів рядка. */
const INTERVAL_KEYS = new Set(['coreSize', 'coreLength'])

/** Поле рядка журналу в один рядок: назва — у плейсхолдері. */
function LineField({ field, name, lang }: { field: FieldDefinition; name: (string | number)[]; lang: string }) {
  const { t } = useTranslation()
  const label = localized(field.label, lang)
  const rules = field.required ? [{ required: true, message: t('validation.required') }] : []
  const style = { marginBottom: 8 }
  switch (field.type) {
    case 'number':
    case 'integer':
      return (
        <Form.Item name={name} rules={rules} style={style}>
          <InputNumber
            placeholder={label}
            min={field.min}
            max={field.max}
            precision={field.type === 'integer' ? 0 : undefined}
            suffix={field.unit}
            decimalSeparator=","
            style={{ width: 130 }}
          />
        </Form.Item>
      )
    case 'boolean':
      return (
        <Form.Item name={name} valuePropName="checked" style={style}>
          <Checkbox>{label}</Checkbox>
        </Form.Item>
      )
    case 'enum':
      return (
        <Form.Item name={name} rules={rules} style={{ ...style, width: 160 }}>
          <Select allowClear placeholder={label} options={(field.options ?? []).map((o) => ({ value: o, label: o }))} />
        </Form.Item>
      )
    default:
      return (
        <Form.Item name={name} rules={rules} style={{ ...style, width: 160 }}>
          <Input placeholder={label} />
        </Form.Item>
      )
  }
}

interface Props {
  form: FormInstance
  codes: ActivityCode[]
  taskOptions: TaskOption[]
  /** Свердловини попереднього рапорту з останнім «до» — задача й глибина за замовчуванням */
  prefill: IntervalStart[]
  editable: boolean
  /** Замовник: задачу обирає лише в рядках буріння (як свердловину), інші задачі не бачить */
  client?: boolean
  firstFrom: () => Dayjs
  /** Кількість елементів рапорту за індексом рядка (серед заповнених рядків, як у запиті) */
  itemCounts?: Map<number, number>
  /** Позиції витрат, прив'язані до кодів операцій: вносяться під рядком з таким кодом */
  rowItems?: ConsumableItem[]
}

/**
 * Журнал часу з обсягом рядка за видом коду: інтервальний код («Буріння») відкриває під рядком інтервал
 * (глибина від / до, типорозмір, керн, вихід, інші поля коду), код «кількість» — кількість в одиниці коду й
 * поля рядка. Задача (послуга тієї ж розмірності) й «від» підставляються з попередніх рядків або зміни.
 */
export function TimeLogFields({ form, codes, taskOptions, prefill, editable, client, firstFrom, itemCounts, rowItems }: Props) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const rows = Form.useWatch('times', form) as TimeRow[] | undefined
  const drilling = new Set(codes.filter((c) => c.volumeKind === 'interval').map((c) => c.id))
  const quantityCodes = new Set(codes.filter((c) => c.volumeKind === 'quantity').map((c) => c.id))
  const itemCodes = new Set(codes.filter((c) => c.volumeKind === 'items').map((c) => c.id))
  // Індекс рядка в запиті: лише заповнені рядки (з часом і кодом)
  const requestIndex = new Map<number, number>()
  ;(rows ?? []).forEach((x, i) => {
    if (x?.from && x?.to && x?.activityCodeId) requestIndex.set(i, requestIndex.size)
  })
  const codeById = new Map(codes.map((c) => [c.id, c]))
  const serviceOf = new Map(taskOptions.map((o) => [o.id, o.serviceId ?? undefined]))
  const holeTasks = taskOptions.filter((o) => o.serviceId)
  /** Задачі послуг, що підходять коду за розмірністю. */
  const tasksFor = (codeId: string | undefined) => {
    // Обсяг «з реєстру елементів» — у штуках на будь-якій послузі
    if (codeId && itemCodes.has(codeId)) return holeTasks
    const unit = codeId ? codeById.get(codeId)?.unit : undefined
    return holeTasks.filter((o) => fitsUnit(o.serviceUnit, unit))
  }
  const codeOptions = codes.map((c) => ({ value: c.id, label: `${c.code} · ${localized(c.name, lang)}` }))
  const allTaskOptions = taskOptions.map((o) => ({ value: o.id, label: `#${o.number} ${o.title}` }))
  const serviceTaskOptions = (codeId: string | undefined) =>
    tasksFor(codeId).map((o) => ({ value: o.id, label: client ? (o.serviceCode ?? o.title) : `#${o.number} ${o.title}` }))
  const required = [{ required: true, message: t('validation.required') }]
  /** Чому список послуг порожній: немає задач послуг або жодна не підходить одиницею коду. */
  const noServiceText = (codeId: string | undefined) => {
    if (holeTasks.length === 0) return t('volume.noServiceTasks')
    const unit = codeId ? codeById.get(codeId)?.unit : undefined
    const units = [...new Set(holeTasks.map((o) => o.serviceUnit).filter((u): u is string => !!u))]
    return t('volume.noFittingServices', {
      unit: unitLabel(t, unit),
      units: units.map((u) => unitLabel(t, u)).join(', '),
    })
  }

  const current = (): TimeRow[] => (form.getFieldValue('times') as TimeRow[] | undefined) ?? []

  /**
   * Задача за замовчуванням для коду з обсягом: з попереднього рядка того ж виду (тієї ж розмірності), для
   * інтервалу — з попередньої зміни, далі — перша відкрита задача послуги, що підходить коду.
   */
  const defaultTask = (index: number, codeId: string) => {
    const fitting = tasksFor(codeId)
    const ids = new Set(fitting.map((o) => o.id))
    const list = current()
    for (let i = index - 1; i >= 0; i--) {
      const row = list[i]
      if (row?.taskId && ids.has(row.taskId) && row.activityCodeId && codeById.get(row.activityCodeId)?.volumeKind !== 'none')
        return row.taskId
    }
    if (drilling.has(codeId)) {
      const fromPrevious = prefill.find((p) => p.taskId && ids.has(p.taskId))?.taskId
      if (fromPrevious) return fromPrevious
    }
    return (fitting.find((o) => o.statusCategory === 'active') ?? fitting[0])?.id
  }

  /** «Від» для свердловини задачі: останнє «до» вище в рапорті або з попередніх змін. */
  const nextDepth = (taskId: string | undefined, index: number) => {
    const service = taskId ? serviceOf.get(taskId) : undefined
    if (!service) return undefined
    const list = current()
    for (let i = index - 1; i >= 0; i--) {
      const row = list[i]
      if (row?.taskId && serviceOf.get(row.taskId) === service && row.interval?.depthTo != null) return row.interval.depthTo
    }
    return prefill.find((p) => p.serviceId === service)?.depthFrom
  }

  const fillDepth = (index: number, taskId: string | undefined) => {
    if (current()[index]?.interval?.depthFrom != null) return
    const depth = nextDepth(taskId, index)
    if (depth != null) form.setFieldValue(['times', index, 'interval', 'depthFrom'], depth)
  }

  const onCodeChange = (index: number, codeId: string) => {
    if (!drilling.has(codeId) && !quantityCodes.has(codeId) && !itemCodes.has(codeId)) return
    let task = current()[index]?.taskId
    if (!task || !tasksFor(codeId).some((o) => o.id === task)) {
      task = defaultTask(index, codeId)
      form.setFieldValue(['times', index, 'taskId'], task)
    }
    if (drilling.has(codeId)) fillDepth(index, task)
  }

  return (
    <Form.List name="times">
      {(fields, { add, remove }) => (
        <>
          {fields.map((field) => {
            const row = rows?.[field.name]
            const isDrilling = !!row?.activityCodeId && drilling.has(row.activityCodeId)
            const isQuantity = !!row?.activityCodeId && quantityCodes.has(row.activityCodeId)
            const isItems = !!row?.activityCodeId && itemCodes.has(row.activityCodeId)
            const rowIndex = requestIndex.get(field.name)
            const itemCount = rowIndex != null ? (itemCounts?.get(rowIndex) ?? 0) : 0
            const code = row?.activityCodeId ? codeById.get(row.activityCodeId) : undefined
            const extraFields = (code?.lineFields ?? []).filter((f) => !isDrilling || !INTERVAL_KEYS.has(f.key))
            // Типорозмір і керн — лише якщо вони є в полях рядка коду (буріння на воду їх не має)
            const hasCoreSize = (code?.lineFields ?? []).some((f) => f.key === 'coreSize')
            const hasCoreLength = (code?.lineFields ?? []).some((f) => f.key === 'coreLength')
            const interval = row?.interval
            const meters =
              interval?.depthFrom != null && interval?.depthTo != null ? interval.depthTo - interval.depthFrom : undefined
            return (
              <div key={field.key} data-testid={`time-row-${field.name}`} style={{ marginBottom: isDrilling || isQuantity ? 4 : 0 }}>
                <Flex gap={8} align="start" wrap>
                  <Form.Item name={[field.name, 'from']} rules={required} style={{ marginBottom: 8 }}>
                    <TimePicker format="HH:mm" minuteStep={5} needConfirm={false} placeholder={t('reports.from')} style={{ width: 100 }} />
                  </Form.Item>
                  <Form.Item name={[field.name, 'to']} rules={required} style={{ marginBottom: 8 }}>
                    <TimePicker format="HH:mm" minuteStep={5} needConfirm={false} placeholder={t('reports.to')} style={{ width: 100 }} />
                  </Form.Item>
                  <Form.Item name={[field.name, 'activityCodeId']} rules={required} style={{ marginBottom: 8, width: 260 }}>
                    <Select
                      showSearch={{ optionFilterProp: 'label' }}
                      placeholder={t('reports.activityCode')}
                      options={codeOptions}
                      onChange={(value: string) => onCodeChange(field.name, value)}
                    />
                  </Form.Item>
                  {client && !isDrilling && !isQuantity && !isItems ? (
                    <Form.Item name={[field.name, 'taskId']} hidden>
                      <Input />
                    </Form.Item>
                  ) : (
                    <Form.Item
                      name={[field.name, 'taskId']}
                      rules={isDrilling ? required : undefined}
                      style={{ marginBottom: 8, width: client ? 160 : 260 }}
                    >
                      <Select
                        allowClear={!isDrilling}
                        showSearch={{ optionFilterProp: 'label' }}
                        placeholder={isDrilling ? t('reports.hole') : isQuantity || isItems ? t('volume.service') : t('reports.task')}
                        options={isDrilling || isQuantity || isItems ? serviceTaskOptions(row?.activityCodeId) : allTaskOptions}
                        notFoundContent={
                          isDrilling || isQuantity || isItems ? (
                            <Typography.Text type="secondary" style={{ whiteSpace: 'normal' }}>
                              {noServiceText(row?.activityCodeId)}
                            </Typography.Text>
                          ) : undefined
                        }
                        onChange={(value: string | undefined) => isDrilling && fillDepth(field.name, value)}
                      />
                    </Form.Item>
                  )}
                  <Form.Item name={[field.name, 'comment']} style={{ marginBottom: 8, flex: 1, minWidth: 140 }}>
                    <Input placeholder={t('reports.comment')} />
                  </Form.Item>
                  {editable && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
                </Flex>
                {isDrilling && (
                  <Flex gap={8} align="start" wrap style={{ paddingInlineStart: 24 }}>
                    <Typography.Text type="secondary" style={{ lineHeight: '32px' }}>
                      └ {t('reports.interval')}
                    </Typography.Text>
                    <Form.Item name={[field.name, 'interval', 'depthFrom']} style={{ marginBottom: 8 }}>
                      <InputNumber min={0} step={0.1} placeholder={t('reports.depthFrom')} suffix="m" decimalSeparator="," style={{ width: 120 }} />
                    </Form.Item>
                    <Form.Item name={[field.name, 'interval', 'depthTo']} style={{ marginBottom: 8 }}>
                      <InputNumber min={0} step={0.1} placeholder={t('reports.depthTo')} suffix="m" decimalSeparator="," style={{ width: 120 }} />
                    </Form.Item>
                    {hasCoreSize && (
                      <Form.Item name={[field.name, 'interval', 'coreSize']} style={{ marginBottom: 8, width: 90 }}>
                        <AutoComplete options={CORE_SIZES} placeholder={t('reports.coreSize')} />
                      </Form.Item>
                    )}
                    {hasCoreLength && (
                      <Form.Item name={[field.name, 'interval', 'coreLength']} style={{ marginBottom: 8 }}>
                        <InputNumber min={0} step={0.1} placeholder={t('reports.coreLength')} suffix="m" decimalSeparator="," style={{ width: 130 }} />
                      </Form.Item>
                    )}
                    {extraFields.map((f) => (
                      <LineField key={f.key} field={f} name={[field.name, 'interval', 'fields', f.key]} lang={lang} />
                    ))}
                    <Typography.Text type="secondary" style={{ lineHeight: '32px', minWidth: 110 }}>
                      {meters != null && meters > 0
                        ? `${Math.round(meters * 100) / 100} m` +
                          (interval?.coreLength != null ? ` · ${Math.round((interval.coreLength / meters) * 1000) / 10}%` : '')
                        : ''}
                    </Typography.Text>
                  </Flex>
                )}
                {(isItems || itemCount > 0) && (
                  <Typography.Text type="secondary" data-testid={`row-items-${field.name}`} style={{ display: 'block', paddingInlineStart: 24, marginBottom: 8 }}>
                    {t('items.inRow', { count: itemCount })}
                  </Typography.Text>
                )}
                {rowItems && (
                  <RowConsumables
                    rowName={field.name}
                    items={rowItems.filter((i) => !!row?.activityCodeId && i.activityCodeIds.includes(row.activityCodeId))}
                    allItems={rowItems}
                    hasValues={(row?.consumables ?? []).length > 0}
                    editable={editable}
                    lang={lang}
                  />
                )}
                {isQuantity && (
                  <Flex gap={8} align="start" wrap style={{ paddingInlineStart: 24 }}>
                    <Typography.Text type="secondary" style={{ lineHeight: '32px' }}>
                      └ {t('volume.quantity')}
                    </Typography.Text>
                    <Form.Item name={[field.name, 'volume', 'quantity']} style={{ marginBottom: 8 }}>
                      <InputNumber
                        min={0}
                        step={0.1}
                        placeholder={t('volume.quantity')}
                        suffix={unitLabel(t, code?.unit)}
                        decimalSeparator=","
                        style={{ width: 150 }}
                      />
                    </Form.Item>
                    {extraFields.map((f) => (
                      <LineField key={f.key} field={f} name={[field.name, 'volume', 'fields', f.key]} lang={lang} />
                    ))}
                  </Flex>
                )}
              </div>
            )
          })}
          {editable && (
            <Button
              type="dashed"
              icon={<PlusOutlined />}
              onClick={() => {
                const list = current()
                const last = list[list.length - 1]
                const index = list.length
                add({ from: last?.to ?? firstFrom(), activityCodeId: last?.activityCodeId, taskId: last?.taskId })
                if (last?.activityCodeId && drilling.has(last.activityCodeId)) {
                  if (last.interval?.coreSize) form.setFieldValue(['times', index, 'interval', 'coreSize'], last.interval.coreSize)
                  fillDepth(index, last.taskId)
                }
              }}
            >
              {t('reports.addTime')}
            </Button>
          )}
        </>
      )}
    </Form.List>
  )
}

/**
 * Витрати під рядком журналу: лише позиції, прив'язані до коду рядка. Без таких позицій і без внесених витрат —
 * нічого не показується. Позиція не цього коду (код рядка змінили) лишається у виборі — сервер підкаже помилку.
 */
function RowConsumables({ rowName, items, allItems, hasValues, editable, lang }: {
  rowName: number
  items: ConsumableItem[]
  allItems: ConsumableItem[]
  hasValues: boolean
  editable: boolean
  lang: string
}) {
  const { t } = useTranslation()
  const form = Form.useFormInstance()
  const list = (Form.useWatch(['times', rowName, 'consumables'], form) ?? []) as { itemId?: string }[]
  if (items.length === 0 && !hasValues) return null
  const byId = new Map(allItems.map((i) => [i.id, i]))
  const required = [{ required: true, message: t('validation.required') }]
  return (
    <Form.List name={[rowName, 'consumables']}>
      {(fields, { add, remove }) => (
        <div data-testid={`row-consumables-${rowName}`} style={{ paddingInlineStart: 24 }}>
          {fields.map((f) => {
            const chosen = list[f.name]?.itemId
            const options = [...items, ...(chosen && !items.some((i) => i.id === chosen) && byId.get(chosen) ? [byId.get(chosen)!] : [])]
            return (
              <Flex key={f.key} gap={8} align="start" wrap>
                <Typography.Text type="secondary" style={{ lineHeight: '32px' }}>
                  └ {t('reports.rowConsumable')}
                </Typography.Text>
                <Form.Item name={[f.name, 'itemId']} rules={required} style={{ marginBottom: 8, width: 220 }}>
                  <Select
                    showSearch={{ optionFilterProp: 'label' }}
                    placeholder={t('reports.item')}
                    options={options.map((i) => ({ value: i.id, label: localized(i.name, lang) }))}
                  />
                </Form.Item>
                <Form.Item name={[f.name, 'quantity']} rules={required} style={{ marginBottom: 8 }}>
                  <InputNumber min={0} step={1} decimalSeparator="," suffix={chosen ? byId.get(chosen)?.unit : undefined} style={{ width: 130 }} />
                </Form.Item>
                <Form.Item name={[f.name, 'comment']} style={{ marginBottom: 8, flex: 1, minWidth: 120 }}>
                  <Input placeholder={t('reports.comment')} />
                </Form.Item>
                {editable && <Button icon={<DeleteOutlined />} onClick={() => remove(f.name)} />}
              </Flex>
            )
          })}
          {editable && items.length > 0 && (
            <Button
              size="small"
              type="link"
              icon={<PlusOutlined />}
              data-testid={`row-consumable-add-${rowName}`}
              onClick={() => add(items.length === 1 ? { itemId: items[0].id } : {})}
              style={{ paddingInlineStart: 0, marginBottom: 8 }}
            >
              {t('reports.addRowConsumable')}
            </Button>
          )}
        </div>
      )}
    </Form.List>
  )
}
