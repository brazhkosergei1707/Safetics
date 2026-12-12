import { DatePicker, Form, Input, InputNumber, Select, Switch, TreeSelect } from 'antd'
import dayjs from 'dayjs'
import { useTranslation } from 'react-i18next'
import type { FieldDefinition } from '../api/assets'
import { type LookupValue, useLookupLists } from '../api/items'
import { localized } from '../i18n/localized'

/** Поле форми за описом поля типу (обладнання чи послуги). Значення — у attributes.<key>. */
export function AttributeField({
  field,
  language,
  namePrefix = 'attributes',
}: {
  field: FieldDefinition
  language: string
  /** Об'єкт форми, у який пишеться значення: attributes (за замовчуванням) або closingValues */
  namePrefix?: string
}) {
  const { t } = useTranslation()
  const lists = useLookupLists(field.type === 'lookup')
  const name = [namePrefix, field.key]
  const label = localized(field.label, language)
  const rules = field.required ? [{ required: true, message: t('validation.required') }] : []

  switch (field.type) {
    case 'number':
    case 'integer':
      return (
        <Form.Item name={name} label={label} rules={rules}>
          <InputNumber
            style={{ width: '100%' }}
            min={field.min}
            max={field.max}
            precision={field.type === 'integer' ? 0 : undefined}
            suffix={field.unit}
            decimalSeparator=","
          />
        </Form.Item>
      )
    case 'boolean':
      return (
        <Form.Item name={name} label={label} valuePropName="checked">
          <Switch />
        </Form.Item>
      )
    case 'date':
      return (
        <Form.Item
          name={name}
          label={label}
          rules={rules}
          getValueProps={(value) => ({ value: value ? dayjs(value as string) : null })}
          normalize={(value: dayjs.Dayjs | null) => (value ? value.format('YYYY-MM-DD') : null)}
        >
          <DatePicker style={{ width: '100%' }} format="DD.MM.YYYY" />
        </Form.Item>
      )
    case 'lookup': {
      // Дерево довідника; деактивовані значення не обираються, але показуються, якщо вже збережені
      const values = (lists.data ?? []).find((l) => l.code === field.lookup)?.values ?? []
      interface Node {
        value: string
        title: string
        disabled: boolean
        children: Node[]
      }
      const tree = (parent?: string): Node[] =>
        values
          .filter((v: LookupValue) => (v.parentId ?? undefined) === parent)
          .map((v: LookupValue) => ({ value: v.id, title: localized(v.label, language), disabled: !v.active, children: tree(v.id) }))
      return (
        <Form.Item name={name} label={label} rules={rules}>
          <TreeSelect allowClear showSearch treeNodeFilterProp="title" treeDefaultExpandAll treeData={tree()} />
        </Form.Item>
      )
    }
    case 'enum':
      return (
        <Form.Item name={name} label={label} rules={rules}>
          <Select allowClear options={(field.options ?? []).map((o) => ({ value: o, label: o }))} />
        </Form.Item>
      )
    case 'text':
      return (
        <Form.Item name={name} label={label} rules={rules}>
          <Input.TextArea rows={3} maxLength={5000} />
        </Form.Item>
      )
    default:
      return (
        <Form.Item name={name} label={label} rules={rules}>
          <Input maxLength={500} suffix={field.unit} />
        </Form.Item>
      )
  }
}
