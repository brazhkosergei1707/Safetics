import { ExportOutlined, PlusOutlined } from '@ant-design/icons'
import { App, Button, DatePicker, Dropdown, Form, Input, Modal, Popconfirm, Select } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { type PlanItem, type PlanRig, type PlanWarning, useDeletePlan, useSavePlan } from '../../api/plans'
import type { Project } from '../../api/projects'
import { type ServiceType, useProjectServices, useServiceTypes } from '../../api/services'
import { localized } from '../../i18n/localized'
import { useServiceUnits } from '../services/units'

const DATE = 'YYYY-MM-DD'

/** Що відкрити: наявний план, або новий — з підставленою буровою, датою чи послугою. */
export interface PlanTarget {
  item?: PlanItem
  assetId?: string
  serviceId?: string
  startDate?: string
}

/** Нова послуга з форми плану: тип, робоча одиниця й дати. */
export interface NewServiceTarget {
  type: ServiceType
  assetId?: string
  plannedStart?: string
  plannedEnd?: string
}

interface Values {
  assetId: string
  serviceId: string
  startDate: Dayjs
  endDate: Dayjs
  note?: string
}

/** Форма плану: бурова, послуга (заплановано / в роботі), дати з / по, примітка. */
export function PlanModal({
  project,
  rigs,
  target,
  onClose,
  onNewService,
  onOpenService,
}: {
  project: Project
  rigs: PlanRig[]
  target?: PlanTarget
  onClose: () => void
  /** «+ Нова послуга»: закрити форму плану й відкрити форму послуги */
  onNewService?: (target: NewServiceTarget) => void
  /** «Відкрити послугу»: картка обраної послуги поверх календаря */
  onOpenService?: (serviceId: string) => void
}) {
  const { t, i18n } = useTranslation()
  const serviceTypes = useServiceTypes()
  const { message } = App.useApp()
  const [form] = Form.useForm<Values>()
  const services = useProjectServices(project.id, !!target)
  const save = useSavePlan(project.id)
  const remove = useDeletePlan()
  const item = target?.item
  // Лише робочі одиниці, тип яких виконує тип обраної послуги
  const units = useServiceUnits(project.id, !!target)
  const serviceId = Form.useWatch('serviceId', form) as string | undefined
  const serviceType = (services.data ?? []).find((s) => s.id === serviceId)?.typeId
  const allowed = new Set(units.options(serviceType).map((u) => u.value))
  const rigOptions = rigs
    .filter((r) => !serviceType || allowed.has(r.assetId) || r.assetId === item?.assetId)
    .map((r) => ({ value: r.assetId, label: r.assetCode }))

  const start = target?.startDate ? dayjs(target.startDate) : undefined
  const initialValues: Partial<Values> = item
    ? {
        assetId: item.assetId,
        serviceId: item.serviceId,
        startDate: dayjs(item.startDate),
        endDate: dayjs(item.endDate),
        note: item.note ?? undefined,
      }
    : {
        assetId: target?.assetId ?? (rigs.length === 1 ? rigs[0].assetId : undefined),
        serviceId: target?.serviceId,
        startDate: start,
        endDate: start,
      }

  const unitId = Form.useWatch('assetId', form) as string | undefined
  const options = (services.data ?? [])
    .filter((s) => s.status === 'planned' || s.status === 'in_progress' || s.id === item?.serviceId)
    // Одна смуга на послугу: уже заплановані — лише переносяться
    .filter((s) => !s.assetId || s.id === item?.serviceId)
    .filter((s) => !unitId || units.loading || units.performs(unitId, s.typeId) || s.id === item?.serviceId)
    .map((s) => ({ value: s.id, label: s.name ? `${s.code} · ${s.name}` : s.code }))

  // Нова послуга — типи, які виконує обрана робоча одиниця
  const newTypes = (serviceTypes.data ?? []).filter(
    (type) => !type.archived && (!unitId || units.loading || units.performs(unitId, type.id)),
  )

  const showWarnings = (warnings: PlanWarning[]) => {
    for (const w of warnings) {
      message.warning(
        t('plan.overlapWarning', {
          code: w.serviceCode,
          from: dayjs(w.startDate).format('DD.MM'),
          to: dayjs(w.endDate).format('DD.MM'),
        }),
      )
    }
  }

  const submit = (values: Values) =>
    save.mutate(
      {
        id: item?.id,
        body: {
          assetId: values.assetId,
          serviceId: values.serviceId,
          startDate: values.startDate.format(DATE),
          endDate: values.endDate.format(DATE),
          note: values.note,
          version: item?.version,
        },
      },
      {
        onSuccess: (result) => {
          showWarnings(result.warnings)
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )

  return (
    <Modal
      open={!!target}
      title={item ? t('plan.editTitle', { code: item.serviceCode }) : t('plan.newTitle')}
      onCancel={onClose}
      destroyOnHidden
      footer={[
        item && (
          <Popconfirm
            key="delete"
            title={t('plan.deleteConfirm')}
            onConfirm={() =>
              remove.mutate(item.id, {
                onSuccess: onClose,
                onError: (error) => message.error(errorMessage(error, t)),
              })
            }
          >
            <Button danger loading={remove.isPending} style={{ float: 'left' }}>
              {t('common.delete')}
            </Button>
          </Popconfirm>
        ),
        <Button key="cancel" onClick={onClose}>
          {t('common.cancel')}
        </Button>,
        <Button key="save" type="primary" loading={save.isPending} onClick={() => form.submit()}>
          {t('common.save')}
        </Button>,
      ]}
    >
      <Form<Values> form={form} name="plan" layout="vertical" onFinish={submit} initialValues={initialValues} preserve={false}>
        <Form.Item name="assetId" label={t('plan.rig')} rules={[{ required: true, message: t('validation.required') }]}>
          <Select options={rigOptions} />
        </Form.Item>
        <Form.Item
          name="serviceId"
          label={t('plan.service')}
          rules={[{ required: true, message: t('validation.required') }]}
        >
          <Select showSearch={{ optionFilterProp: 'label' }} loading={services.isPending} options={options} />
        </Form.Item>
        {onOpenService && serviceId && (
          <Button
            type="link"
            icon={<ExportOutlined />}
            style={{ marginTop: -16, paddingLeft: 0 }}
            data-testid="plan-open-service"
            onClick={() => onOpenService(serviceId)}
          >
            {t('plan.openService')}
          </Button>
        )}
        {!item && onNewService && newTypes.length > 0 && (
          <Dropdown
            trigger={['click']}
            menu={{
              items: newTypes.map((type) => ({ key: type.id, label: localized(type.name, i18n.language) })),
              onClick: ({ key }) => {
                const values = form.getFieldsValue()
                onNewService({
                  type: newTypes.find((type) => type.id === key)!,
                  assetId: values.assetId,
                  plannedStart: values.startDate?.format(DATE),
                  plannedEnd: (values.endDate ?? values.startDate)?.format(DATE),
                })
              },
            }}
          >
            <Button type="link" icon={<PlusOutlined />} style={{ marginTop: -16, paddingLeft: 0 }} data-testid="plan-new-service">
              {t('plan.newService')}
            </Button>
          </Dropdown>
        )}
        <Form.Item
          name="startDate"
          label={t('plan.startDate')}
          rules={[{ required: true, message: t('validation.required') }]}
        >
          <DatePicker
            format="DD.MM.YYYY"
            style={{ width: '100%' }}
            onChange={(value) => {
              const end = form.getFieldValue('endDate') as Dayjs | undefined
              if (value && (!end || end.isBefore(value, 'day'))) form.setFieldValue('endDate', value)
            }}
          />
        </Form.Item>
        <Form.Item name="endDate" label={t('plan.endDate')} rules={[{ required: true, message: t('validation.required') }]}>
          <DatePicker format="DD.MM.YYYY" style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="note" label={t('plan.note')}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  )
}
