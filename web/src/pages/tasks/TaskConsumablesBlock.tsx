import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import { App, Button, Divider, Flex, Form, Input, InputNumber, Select, Typography } from 'antd'
import { useEffect } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { useConsumableItems } from '../../api/reportCatalogs'
import { useSaveTaskConsumables, useTaskConsumables } from '../../api/tasks'
import { localized } from '../../i18n/localized'

interface Row {
  itemId?: string
  quantity?: number
  comment?: string
}

/**
 * Витрати задачі (заправка генератора, витратники ремонту): лише загальні позиції витрат — прив'язані до кодів
 * операцій вносяться в рапорт під рядком. Змінює виконавець, менеджер чи супервайзер, поки задача відкрита.
 */
export function TaskConsumablesBlock({ taskId }: { taskId: string }) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const [form] = Form.useForm<{ items: Row[] }>()
  const consumables = useTaskConsumables(taskId)
  const catalog = useConsumableItems(false)
  const save = useSaveTaskConsumables()
  const data = consumables.data
  const rows = (Form.useWatch('items', form) ?? []) as Row[]

  useEffect(() => {
    if (!data) return
    form.setFieldsValue({
      items: data.items.map((x) => ({ itemId: x.itemId, quantity: x.quantity, comment: x.comment ?? undefined })),
    })
  }, [data, form])

  if (!data || (!data.canEdit && data.items.length === 0)) return null
  const general = (catalog.data ?? []).filter((i) => i.activityCodeIds.length === 0 && !i.serialTracked)
  const byId = new Map((catalog.data ?? []).map((i) => [i.id, i]))
  // Внесені позиції — у виборі навіть якщо їх уже прив'язали до коду чи архівували
  const saved = data.items.filter((x) => !general.some((i) => i.id === x.itemId))
  const options = [
    ...general.map((i) => ({ value: i.id, label: localized(i.name, lang) })),
    ...saved.map((x) => ({ value: x.itemId, label: localized(x.itemName, lang) })),
  ]
  const unitOf = (id?: string) => (id ? (byId.get(id)?.unit ?? data.items.find((x) => x.itemId === id)?.unit) : undefined)
  const required = [{ required: true, message: t('validation.required') }]

  const onFinish = (v: { items: Row[] }) =>
    save.mutate(
      {
        id: taskId,
        body: {
          items: (v.items ?? [])
            .filter((x) => x.itemId && x.quantity != null)
            .map((x) => ({ itemId: x.itemId!, quantity: x.quantity!, comment: x.comment })),
        },
      },
      {
        onSuccess: () => message.success(t('common.saved')),
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )

  return (
    <div data-testid="task-consumables">
      <Divider titlePlacement="start">{t('reports.consumables')}</Divider>
      <Form form={form} onFinish={onFinish} disabled={!data.canEdit} name={`task-consumables-${taskId}`}>
        <Form.List name="items">
          {(fields, { add, remove }) => (
            <>
              {fields.map((field) => (
                <Flex key={field.key} gap={8} align="start" wrap>
                  <Form.Item name={[field.name, 'itemId']} rules={required} style={{ marginBottom: 8, width: 240 }}>
                    <Select showSearch={{ optionFilterProp: 'label' }} placeholder={t('reports.item')} options={options} />
                  </Form.Item>
                  <Form.Item name={[field.name, 'quantity']} rules={required} style={{ marginBottom: 8 }}>
                    <InputNumber min={0} step={1} decimalSeparator="," suffix={unitOf(rows[field.name]?.itemId)} style={{ width: 130 }} />
                  </Form.Item>
                  <Form.Item name={[field.name, 'comment']} style={{ marginBottom: 8, flex: 1, minWidth: 120 }}>
                    <Input placeholder={t('reports.comment')} />
                  </Form.Item>
                  {data.canEdit && <Button icon={<DeleteOutlined />} onClick={() => remove(field.name)} />}
                </Flex>
              ))}
              {data.canEdit && (
                <Flex gap={8} align="center" wrap>
                  <Button size="small" type="dashed" icon={<PlusOutlined />} onClick={() => add({})}>
                    {t('reports.addConsumable')}
                  </Button>
                  <Button size="small" type="primary" loading={save.isPending} onClick={() => form.submit()}
                    data-testid="task-consumables-save">
                    {t('tasks.saveConsumables')}
                  </Button>
                  <Typography.Text type="secondary">{t('tasks.consumablesHint')}</Typography.Text>
                </Flex>
              )}
            </>
          )}
        </Form.List>
      </Form>
    </div>
  )
}
