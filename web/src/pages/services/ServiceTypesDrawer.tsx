import { PlusOutlined } from '@ant-design/icons'
import { App, Button, Divider, Drawer, Flex, Form, Input, InputNumber, List, Select, Switch, Tag, Typography } from 'antd'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { type ServiceType, useArchiveServiceType, useSaveServiceType, useServiceTypes } from '../../api/services'
import { useTaskTypes } from '../../api/tasks'
import { FieldsEditor } from '../../components/FieldsEditor'
import { type FieldFormValues, fieldsFromForm, fieldsToForm } from '../../components/fieldsForm'
import { localized } from '../../i18n/localized'
import { SERVICE_UNITS } from '../shifts/volume'

interface FormValues {
  code: string
  name: string
  fields: FieldFormValues[]
  taskTypeId?: string
  unit?: ServiceType['unit']
  contractQuantity?: number
  numberPrefix?: string
}

/**
 * Типи послуг компанії (свердловина, замовлення…): назва, поля й тип головної задачі. catalog.manage.
 * Відкривається з «Робочих одиниць і обладнання» → «Типи». startNew — одразу форма нового типу (з картки
 * типу робочої одиниці); onSaved — збережений тип (додається в послуги одиниці), після чого вікно закривається.
 */
export function ServiceTypesDrawer({
  open,
  onClose,
  startNew,
  onSaved,
}: {
  open: boolean
  onClose: () => void
  startNew?: boolean
  onSaved?: (type: ServiceType) => void
}) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const types = useServiceTypes(true)
  const save = useSaveServiceType()
  const archive = useArchiveServiceType()
  const taskTypes = useTaskTypes(false, open)
  const [form] = Form.useForm<FormValues>()
  const [editing, setEditing] = useState<{ type?: ServiceType } | null>(null)
  /** Типово — робочі типи; перемикач «Архів» показує лише архівні */
  const [showArchived, setShowArchived] = useState(false)
  const lang = i18n.language

  useEffect(() => {
    if (open && startNew) startEdit()
    // startEdit стабільний за змістом: лише форма й стан
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, startNew])

  const startEdit = (type?: ServiceType) => {
    form.resetFields()
    form.setFieldsValue(
      type
        ? { code: type.code, name: localized(type.name, lang), fields: fieldsToForm(type.fields, lang), taskTypeId: type.taskTypeId, unit: type.unit, contractQuantity: type.contractQuantity ?? undefined, numberPrefix: type.numberPrefix }
        : { fields: [] },
    )
    setEditing({ type })
  }

  const onFinish = (values: FormValues) => {
    save.mutate(
      {
        id: editing?.type?.id,
        body: {
          code: values.code,
          name: { ...(editing?.type?.name ?? {}), [lang]: values.name },
          fields: fieldsFromForm(values.fields, lang),
          taskTypeId: values.taskTypeId,
          unit: values.unit,
          contractQuantity: values.contractQuantity,
          numberPrefix: values.numberPrefix,
        },
      },
      {
        onSuccess: (saved) => {
          message.success(t('common.saved'))
          setEditing(null)
          if (onSaved) {
            onSaved(saved)
            onClose()
          }
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  }

  const required = [{ required: true, message: t('validation.required') }]

  return (
    <Drawer
      open={open}
      onClose={() => {
        setEditing(null)
        onClose()
      }}
      size={720}
      destroyOnHidden
      title={editing ? (editing.type ? localized(editing.type.name, lang) : t('serviceTypes.new')) : t('serviceTypes.title')}
      footer={
        editing && (
          <Flex justify="flex-end" gap={8}>
            <Button onClick={() => setEditing(null)}>{t('common.cancel')}</Button>
            <Button type="primary" loading={save.isPending} onClick={() => form.submit()}>
              {t('common.save')}
            </Button>
          </Flex>
        )
      }
    >
      {!editing ? (
        <>
          <Flex justify="space-between" align="center" style={{ marginBottom: 12 }}>
            <Flex gap={6} align="center">
              <Switch size="small" checked={showArchived} onChange={setShowArchived} data-testid="service-types-archived" />
              <Typography.Text>{t('taskTypes.showArchived')}</Typography.Text>
            </Flex>
            <Button icon={<PlusOutlined />} onClick={() => startEdit()}>
              {t('serviceTypes.new')}
            </Button>
          </Flex>
          <List<ServiceType>
            loading={types.isPending}
            dataSource={(types.data ?? []).filter((type) => type.archived === showArchived)}
            locale={showArchived ? { emptyText: t('taskTypes.noArchived') } : undefined}
            renderItem={(type) => (
              <List.Item
                actions={[
                  <Button key="edit" type="link" size="small" onClick={() => startEdit(type)}>
                    {t('common.edit')}
                  </Button>,
                  <Button
                    key="archive"
                    type="link"
                    size="small"
                    onClick={() =>
                      archive.mutate(
                        { id: type.id, restore: type.archived },
                        { onError: (error) => message.error(errorMessage(error, t)) },
                      )
                    }
                  >
                    {type.archived ? t('customers.restore') : t('assets.archive')}
                  </Button>,
                ]}
              >
                <List.Item.Meta
                  title={
                    <Flex gap={8} align="center">
                      {localized(type.name, lang)}
                      {type.archived && <Tag>{t('validation.archived')}</Tag>}
                    </Flex>
                  }
                  description={`${type.code} · ${t('assetTypes.fieldsCount', { count: type.fields.length })}`}
                />
              </List.Item>
            )}
          />
        </>
      ) : (
        <Form<FormValues> form={form} layout="vertical" onFinish={onFinish} requiredMark="optional">
          <Flex gap={12} wrap>
            <Form.Item name="name" label={t('projects.name')} rules={required} style={{ flex: 1, minWidth: 220 }}>
              <Input />
            </Form.Item>
            <Form.Item name="code" label={t('projects.code')} rules={required} extra={t('personnel.codeHint')}>
              <Input disabled={!!editing.type} style={{ width: 180 }} />
            </Form.Item>
          </Flex>
          <Form.Item name="taskTypeId" label={t('serviceTypes.taskType')} extra={t('serviceTypes.taskTypeHint')}>
            <Select
              allowClear={!editing.type}
              placeholder={t('serviceTypes.taskTypeAuto')}
              loading={taskTypes.isPending}
              options={(taskTypes.data ?? [])
                .filter((tt) => tt.subjectKind === 'service' && tt.syncService)
                .map((tt) => ({ value: tt.id, label: localized(tt.name, lang) }))}
            />
          </Form.Item>
          <Flex gap={12} wrap>
            <Form.Item name="unit" label={t('serviceTypes.unit')} extra={t('serviceTypes.unitHint')}>
              <Select allowClear style={{ width: 200 }} options={SERVICE_UNITS.map((u) => ({ value: u, label: t(`serviceTypes.units.${u}`) }))} />
            </Form.Item>
            <Form.Item name="contractQuantity" label={t('serviceTypes.contract')} extra={t('serviceTypes.contractHint')}>
              <InputNumber min={0} decimalSeparator="," style={{ width: 180 }} />
            </Form.Item>
            <Form.Item name="numberPrefix" label={t('serviceTypes.numberPrefix')} extra={t('serviceTypes.numberPrefixHint')}>
              <Input maxLength={10} style={{ width: 140 }} placeholder="BH" />
            </Form.Item>
          </Flex>
          <Divider titlePlacement="start">{t('assetTypes.fields')}</Divider>
          <FieldsEditor form={form} />
        </Form>
      )}
    </Drawer>
  )
}
