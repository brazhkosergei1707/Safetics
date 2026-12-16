import { App, Button, Checkbox, Flex, Form, type FormInstance, Select, Typography } from 'antd'
import { useEffect } from 'react'
import { useTranslation } from 'react-i18next'
import { errorMessage } from '../../api/formErrors'
import { generateSerials, useSerials } from '../../api/warehouse'

/**
 * Номери в рядку надходження: вводяться (через кому, пробіл, Enter) або «Згенерувати» (КОД-0001…);
 * кількість рядка = кількість номерів.
 */
export function ReceiptSerials({ form, name, itemId }: { form: FormInstance; name: number; itemId: string }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const sync = (values: string[]) => form.setFieldValue(['lines', name, 'quantity'], values.length || undefined)
  const generate = () => {
    const current = (form.getFieldValue(['lines', name, 'serials']) ?? []) as string[]
    const quantity = form.getFieldValue(['lines', name, 'quantity']) as number | undefined
    const count = Math.max(1, (quantity ?? 0) - current.length)
    // Ще не збережені номери сервер не знає — беремо з запасом і відкидаємо вже наявні
    generateSerials(itemId, count + current.length)
      .then((more) => {
        const next = [...current, ...more.filter((s) => !current.includes(s)).slice(0, count)]
        form.setFieldValue(['lines', name, 'serials'], next)
        sync(next)
      })
      .catch((e: Error) => message.error(errorMessage(e, t)))
  }
  return (
    <Flex gap={8} style={{ width: '100%' }} align="start">
      <Form.Item
        name={[name, 'serials']}
        rules={[{ required: true, message: t('validation.required') }]}
        style={{ flex: 1, marginBottom: 8 }}
      >
        <Select
          mode="tags"
          open={false}
          tokenSeparators={[',', ';', ' ']}
          placeholder={t('stock.serialsPlaceholder')}
          onChange={(values: string[]) => sync(values)}
          data-testid="receipt-serials"
        />
      </Form.Item>
      <Button onClick={generate}>{t('stock.generateSerials')}</Button>
    </Flex>
  )
}

/** Номери в рядку переміщення: одиниці позиції на складі відправника (того самого власника). */
export function TransferSerials({ form, name, itemId, warehouseId, ownerCustomerId }: {
  form: FormInstance
  name: number
  itemId: string
  warehouseId?: string
  ownerCustomerId?: string
}) {
  const { t } = useTranslation()
  const units = useSerials({ status: 'in_stock', warehouseId, itemId }, !!warehouseId)
  const options = (units.data ?? [])
    .filter((u) => (u.ownerCustomerId ?? undefined) === (ownerCustomerId ?? undefined))
    .map((u) => ({ value: u.id, label: u.serialNo }))
  return (
    <Form.Item name={[name, 'serials']} rules={[{ required: true, message: t('validation.required') }]} style={{ width: '100%', marginBottom: 8 }}>
      <Select
        mode="multiple"
        showSearch={{ optionFilterProp: 'label' }}
        placeholder={t('stock.serialsPick')}
        options={options}
        onChange={(values: string[]) => form.setFieldValue(['lines', name, 'quantity'], values.length || undefined)}
        data-testid="transfer-serials"
      />
    </Form.Item>
  )
}

/** Інвентаризація серійної позиції: позначити номери, які є, і додати знайдені поза обліком. */
export function InventorySerials({ form, warehouseId, itemId, ownerCustomerId }: {
  form: FormInstance
  warehouseId: string
  itemId: string
  ownerCustomerId?: string
}) {
  const { t } = useTranslation()
  const units = useSerials({ status: 'in_stock', warehouseId, itemId })
  const list = (units.data ?? []).filter((u) => (u.ownerCustomerId ?? undefined) === (ownerCustomerId ?? undefined))
  const key = list.map((u) => u.id).join(',')
  // Спершу позначено всі — знімають позначку з відсутніх
  useEffect(() => {
    form.setFieldValue('presentSerials', key ? key.split(',') : [])
  }, [form, key])
  return (
    <>
      <Form.Item name="presentSerials" label={t('stock.serialsPresent')} extra={t('stock.serialsPresentHint')}>
        {list.length === 0 ? (
          <Typography.Text type="secondary">{t('stock.serialsNone')}</Typography.Text>
        ) : (
          <Checkbox.Group options={list.map((u) => ({ value: u.id, label: u.serialNo }))} data-testid="inventory-serials" />
        )}
      </Form.Item>
      <Form.Item name="newSerials" label={t('stock.serialsFound')}>
        <Select mode="tags" open={false} tokenSeparators={[',', ';', ' ']} placeholder={t('stock.serialsPlaceholder')} />
      </Form.Item>
    </>
  )
}
