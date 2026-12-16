import { App, Alert, Button, DatePicker, Descriptions, Divider, Drawer, Flex, Form, Input, InputNumber, Progress, Select, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { ApiError } from '../../api/client'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import type { Project } from '../../api/projects'
import {
  type ServiceItem,
  type ServiceType,
  useCreateService,
  useCustomerOptions,
  useServiceProgress,
  useUpdateService,
} from '../../api/services'
import { useServiceTasks, useTaskTypes } from '../../api/tasks'
import { AttributeField } from '../../components/AttributeField'
import { localized } from '../../i18n/localized'
import { amount, unitLabel } from '../shifts/volume'
import { ItemsBlock } from '../items/ItemsBlock'
import { TaskTable } from '../tasks/TaskTable'
import { useAssigneeOptions, useTaskRights } from '../tasks/taskRights'
import { useServiceUnits } from './units'

/** Значення вибору «новий замовник: <назва>» у полі замовника. */
const NEW_CUSTOMER = 'new:'

interface FormValues {
  code: string
  name?: string
  customerId?: string
  plannedStart?: Dayjs
  plannedEnd?: Dayjs
  assigneeId?: string
  assetId?: string
  contractQuantity?: number
  attributes: Record<string, unknown>
}

interface Props {
  open: boolean
  project: Project
  type?: ServiceType
  /** undefined — нова послуга */
  service?: ServiceItem
  /** false — лише перегляд (закрита послуга або немає прав) */
  editable: boolean
  /** Менеджер або супервайзер: обирає відповідального (замовник — ні, буде супервайзер) */
  canAssign: boolean
  onClose: () => void
  /** Відкрити задачу з блоку «Задачі» (без нього блок не показується — напр. картка послуги поверх задачі) */
  onOpenTask?: (id: string) => void
  /** Нова послуга з календаря: робоча одиниця й дати смуги */
  defaults?: { assetId?: string; plannedStart?: string; plannedEnd?: string }
}

/** Форма послуги: поля будуються з типу послуги, як у обладнання. */
export function ServiceFormDrawer({
  open,
  project,
  type,
  service,
  editable,
  canAssign,
  onClose,
  onOpenTask,
  defaults,
}: Props) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const { data: session } = useSession()
  const [form] = Form.useForm<FormValues>()
  const create = useCreateService(project.id)
  const update = useUpdateService()
  // Проєкт із замовником — послуга його; без замовника — обов'язковий вибір або новий замовник
  const ownCustomer = !project.customerId
  const canCreateCustomer = hasPermission(session, 'client.create')
  const customers = useCustomerOptions(project.id, open && ownCustomer && editable)
  const [customerSearch, setCustomerSearch] = useState('')
  const typed = customerSearch.trim()
  const exists = (customers.data ?? []).some((c) => c.name.toLowerCase() === typed.toLowerCase())
  // Поточний замовник послуги — навіть якщо його немає у списку (немає прав на перегляд замовників)
  const current =
    service?.customerId && !(customers.data ?? []).some((c) => c.id === service.customerId)
      ? [{ value: service.customerId, label: service.customerName ?? '' }]
      : []
  const customerOptions = [
    ...current,
    ...(customers.data ?? []).map((c) => ({ value: c.id, label: c.name })),
    ...(canCreateCustomer && typed && !exists
      ? [{ value: `${NEW_CUSTOMER}${typed}`, label: t('services.newCustomer', { name: typed }) }]
      : []),
  ]
  const assignees = useAssigneeOptions(project, open && canAssign)
  // Задачі — внутрішня робота підрядника: портал їх не бачить
  const showTasks = open && !!service && !!onOpenTask && hasPermission(session, 'task.view')
  const serviceTasks = useServiceTasks(service?.id, showTasks)
  const taskTypes = useTaskTypes(true, showTasks)
  const progress = useServiceProgress(service?.id, open)
  const rights = useTaskRights(project)
  const lang = i18n.language
  // Робоча одиниця (менеджер, супервайзер): лише одиниці проєкту, тип яких виконує цей тип послуги
  const units = useServiceUnits(project.id, open && canAssign)
  const unitId = Form.useWatch('assetId', form) as string | undefined

  useEffect(() => {
    if (!open) return
    form.resetFields()
    form.setFieldsValue(
      service
        ? {
            code: service.code,
            name: service.name ?? undefined,
            customerId: ownCustomer ? (service.customerId ?? undefined) : undefined,
            // З робочою одиницею — дати її смуги в календарі
            plannedStart: (service.assetId ? service.assetStart : service.plannedStart)
              ? dayjs((service.assetId ? service.assetStart : service.plannedStart)!)
              : undefined,
            plannedEnd: (service.assetId ? service.assetEnd : service.plannedEnd)
              ? dayjs((service.assetId ? service.assetEnd : service.plannedEnd)!)
              : undefined,
            assetId: service.assetId ?? undefined,
            assigneeId: service.assigneeId ?? undefined,
            contractQuantity: service.contractQuantity ?? undefined,
            attributes: service.attributes,
          }
        : {
            attributes: {},
            assetId: defaults?.assetId,
            plannedStart: defaults?.plannedStart ? dayjs(defaults.plannedStart) : undefined,
            plannedEnd: defaults?.plannedEnd ? dayjs(defaults.plannedEnd) : undefined,
          },
    )
  }, [open, service, form, ownCustomer, defaults])

  if (!type) return null

  const onFinish = (values: FormValues) => {
    const attributes = Object.fromEntries(
      Object.entries(values.attributes ?? {}).filter(([, v]) => v !== undefined && v !== null && v !== ''),
    )
    const common = {
      // Номер присвоює сервер (префікс типу + порядковий номер); у наявній — без змін
      code: service?.code ?? '',
      name: values.name,
      customerId: ownCustomer && !values.customerId?.startsWith(NEW_CUSTOMER) ? values.customerId : undefined,
      newCustomerName:
        ownCustomer && values.customerId?.startsWith(NEW_CUSTOMER) ? values.customerId.slice(NEW_CUSTOMER.length) : undefined,
      plannedStart: values.plannedStart?.format('YYYY-MM-DD'),
      plannedEnd: values.plannedEnd?.format('YYYY-MM-DD'),
      // Без права призначати — лишаємо поточного (сервер усе одно не змінить)
      assigneeId: canAssign ? values.assigneeId : (service?.assigneeId ?? undefined),
      // Без права — поточна одиниця (сервер для замовника її не змінює)
      assetId: canAssign ? values.assetId : (service?.assetId ?? undefined),
      contractQuantity: values.contractQuantity,
      attributes,
    }
    const handlers = {
      onSuccess: () => {
        message.success(t('common.saved'))
        onClose()
      },
      onError: (error: Error) => {
        if (error instanceof ApiError && error.code === 'duplicate') {
          form.setFields([{ name: 'code', errors: [t('validation.duplicate')] }])
        } else if (!applyFieldErrors(form, error, t, { newCustomerName: 'customerId' })) {
          message.error(errorMessage(error, t))
        }
      },
    }
    if (service) update.mutate({ id: service.id, body: { ...common, version: service.version } }, handlers)
    else create.mutate({ ...common, typeId: type.id }, handlers)
  }

  const typeName = localized(type.name, i18n.language)
  const fmt = (v?: string | null) => (v ? dayjs(v).format('DD.MM.YYYY HH:mm') : '—')

  return (
    <Drawer
      open={open}
      onClose={onClose}
      size={showTasks ? 760 : 480}
      destroyOnHidden
      title={service ? `${typeName} ${service.code}` : t('services.new', { type: typeName })}
      footer={
        editable && (
          <Flex justify="flex-end" gap={8}>
            <Button onClick={onClose}>{t('common.cancel')}</Button>
            <Button type="primary" loading={create.isPending || update.isPending} onClick={() => form.submit()}>
              {t('common.save')}
            </Button>
          </Flex>
        )
      }
    >
      {service && (
        <Descriptions
          size="small"
          column={1}
          style={{ marginBottom: 16 }}
          items={[
            { label: t('projects.statusLabel'), children: t(`services.status.${service.status}`) },
            { label: t('services.actualStart'), children: fmt(service.actualStart) },
            { label: t('services.actualEnd'), children: fmt(service.actualEnd) },
            ...(service.customerName ? [{ label: t('projects.customer'), children: service.customerName }] : []),
            ...(service.mainTaskNumber != null
              ? [{ label: t('services.mainTask'), children: `#${service.mainTaskNumber}` }]
              : []),
          ]}
        />
      )}
      {progress.data && (progress.data.done > 0 || progress.data.contract != null) && (
        <div data-testid="service-progress" style={{ marginBottom: 16 }}>
          <Typography.Text strong>{t('volume.progress')}</Typography.Text>
          {progress.data.percent != null && (
            <Progress
              percent={Math.min(100, progress.data.percent)}
              format={() => `${progress.data.percent}%`}
              status={progress.data.overContract ? 'exception' : undefined}
            />
          )}
          <Descriptions
            size="small"
            column={2}
            items={[
              { label: t('volume.done'), children: `${amount(progress.data.done, lang)} ${unitLabel(t, progress.data.unit)}` },
              ...(progress.data.contract != null
                ? [
                    { label: t('volume.contract'), children: `${amount(progress.data.contract, lang)} ${unitLabel(t, progress.data.unit)}` },
                    { label: t('volume.remaining'), children: `${amount(progress.data.remaining, lang)} ${unitLabel(t, progress.data.unit)}` },
                  ]
                : []),
              ...(progress.data.productivity != null
                ? [
                    {
                      label: t('volume.productivity'),
                      children: `${amount(progress.data.productivity, lang)} ${t('volume.perHour', { unit: unitLabel(t, progress.data.unit) })}`,
                    },
                  ]
                : []),
              ...(progress.data.reachedDepth != null
                ? [{ label: t('volume.reachedDepth'), children: `${amount(progress.data.reachedDepth, lang)} m` }]
                : []),
              ...(progress.data.drilledMeters != null
                ? [{ label: t('volume.drilledMeters'), children: `${amount(progress.data.drilledMeters, lang)} m` }]
                : []),
            ]}
          />
          {progress.data.overContract && (
            <Alert type="warning" showIcon style={{ marginTop: 8 }} title={t('volume.overContract')} />
          )}
        </div>
      )}
      {service?.cancelReason && (
        <Alert type="warning" showIcon style={{ marginBottom: 16 }} title={t('services.cancelReason')} description={service.cancelReason} />
      )}
      <Form<FormValues> form={form} layout="vertical" onFinish={onFinish} requiredMark="optional" disabled={!editable}>
        <Form.Item name="code" label={t('services.code')} extra={service ? undefined : t('services.codeAuto', { prefix: type.numberPrefix })}>
          <Input maxLength={100} disabled placeholder={`${type.numberPrefix}-…`} />
        </Form.Item>
        <Form.Item name="name" label={t('assets.name')} extra={service ? undefined : t('services.nameDefault')}>
          <Input maxLength={200} data-testid="service-name" />
        </Form.Item>
        {ownCustomer ? (
          <Form.Item
            name="customerId"
            label={t('projects.customer')}
            rules={[{ required: true, message: t('validation.required') }]}
            extra={canCreateCustomer ? t('services.customerHint') : undefined}
          >
            {editable ? (
              <Select
                allowClear
                data-testid="service-customer"
                showSearch={{ optionFilterProp: 'label', onSearch: setCustomerSearch }}
                loading={customers.isPending}
                options={customerOptions}
                onChange={() => setCustomerSearch('')}
              />
            ) : (
              <Input value={service?.customerName ?? ''} disabled />
            )}
          </Form.Item>
        ) : (
          <Form.Item label={t('projects.customer')}>
            <Input value={project.customerName ?? ''} disabled />
          </Form.Item>
        )}
        {canAssign ? (
          <Form.Item name="assetId" label={t('services.unit')} extra={t('services.unitHint')}>
            <Select
              allowClear
              data-testid="service-unit"
              loading={units.loading}
              options={[
                ...units.options(type.id),
                // Поточна одиниця — навіть якщо її вже немає в списку (призначення закінчилось)
                ...(service?.assetId && !units.options(type.id).some((u) => u.value === service.assetId)
                  ? [{ value: service.assetId, label: service.assetCode ?? '' }]
                  : []),
              ]}
              notFoundContent={t('services.noUnits')}
            />
          </Form.Item>
        ) : (
          service?.assetCode && (
            <Form.Item label={t('services.unit')}>
              <Input value={service.assetCode} disabled />
            </Form.Item>
          )
        )}
        <Flex gap={12}>
          <Form.Item
            name="plannedStart"
            label={t('services.plannedStart')}
            rules={unitId ? [{ required: true, message: t('validation.required') }] : undefined}
            extra={
              unitId ? t('services.unitDates') : service?.datesFromPlan ? t('services.datesFromPlan') : undefined
            }
          >
            <DatePicker format="DD.MM.YYYY" disabled={(!unitId && !!service?.datesFromPlan && !service?.assetId) || (!canAssign && !!service?.assetId)} />
          </Form.Item>
          <Form.Item name="plannedEnd" label={t('services.plannedEnd')}>
            <DatePicker format="DD.MM.YYYY" disabled={(!unitId && !!service?.datesFromPlan && !service?.assetId) || (!canAssign && !!service?.assetId)} />
          </Form.Item>
        </Flex>
        {canAssign ? (
          <Form.Item name="assigneeId" label={t('services.assignee')} extra={t('services.assigneeHint')}>
            <Select allowClear showSearch={{ optionFilterProp: 'label' }} options={assignees} />
          </Form.Item>
        ) : (
          service?.assigneeName && (
            <Form.Item label={t('services.assignee')}>
              <Input value={service.assigneeName} disabled />
            </Form.Item>
          )
        )}
        <Form.Item
          name="contractQuantity"
          label={t('volume.contractOwn')}
          extra={
            type.contractQuantity != null
              ? t('volume.contractFromType', { value: amount(type.contractQuantity, lang), unit: unitLabel(t, type.unit) })
              : undefined
          }
        >
          <InputNumber min={0} decimalSeparator="," suffix={unitLabel(t, type.unit)} style={{ width: 200 }} />
        </Form.Item>
        {type.fields.map((field) => (
          <AttributeField key={field.key} field={field} language={i18n.language} />
        ))}
      </Form>
      {showTasks && (
        <>
          <Divider titlePlacement="start">{t('tasks.serviceTasks')}</Divider>
          <Typography.Paragraph type="secondary">{t('tasks.serviceTasksHint')}</Typography.Paragraph>
          <TaskTable
            testId="service-tasks"
            tasks={serviceTasks.data ?? []}
            types={taskTypes.data ?? []}
            loading={serviceTasks.isPending}
            onOpen={onOpenTask!}
          />
        </>
      )}
      {open && service && hasPermission(session, 'item.view') && (
        <ItemsBlock serviceId={service.id} canCreate={rights.full && (service.status === 'planned' || service.status === 'in_progress')} />
      )}
    </Drawer>
  )
}
