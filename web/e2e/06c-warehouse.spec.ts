import { expect, test } from '@playwright/test'
import { t } from './support/i18n.ts'
import { state } from './support/state.ts'
import { as, button, choose, dialog, expectMessage, label, row, submitAndClose, tab } from './support/ui.ts'

// Склад (крок 7, етап 2а): склад проєкту, надходження, інвентаризація, рухи. До закриття проєкту (розділ 11).
test.describe.configure({ mode: 'serial' })

test('13.1–13.3, 13.10 склад проєкту, надходження (і з файлу), інвентаризація', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await page.goto('/stock')
  await expect(page.getByRole('heading', { name: t('stock.title') })).toBeVisible()

  // Склад проєкту з буровою: перший склад проєкту — основний
  const warehouseName = `Склад ${s.run}`
  await page.getByRole('button', { name: t('stock.newWarehouse') }).click()
  const form = dialog(page)
  await form.getByLabel(label(t('projects.name'))).fill(warehouseName)
  await choose(page, form.getByLabel(label(t('stock.project'))), s.projectCode)
  await choose(page, form.getByLabel(label(t('stock.asset'))), s.rig)
  await submitAndClose(form, button(t('common.save')))
  await tab(page, t('stock.warehouses'))
  const created = row(page.getByTestId('stock-warehouses'), warehouseName)
  await expect(created).toContainText(t('stock.default'))
  await expect(created).toContainText(s.rig)

  // Надходження дизпалива на склад проєкту
  await page.getByRole('button', { name: button(t('stock.receipt')) }).click()
  const receipt = dialog(page)
  await choose(page, receipt.getByLabel(label(t('stock.warehouse'))), warehouseName)
  await choose(page, receipt.locator('.ant-select').filter({ hasText: t('reports.item') }).first(), 'Дизельне паливо')
  await receipt.getByPlaceholder(t('stock.quantity')).fill('500')
  await receipt.getByLabel(label(t('stock.documentNumber'))).fill(`ТТН-${s.run}`)
  await submitAndClose(receipt, button(t('common.save')))
  await tab(page, t('stock.balances'))
  const balance = row(page.getByTestId('stock-balances'), warehouseName)
  await expect(balance).toContainText('500')

  // Інвентаризація з рядка залишку: факт 480
  await balance.getByRole('button', { name: t('stock.inventory') }).click()
  const inventory = dialog(page)
  await inventory.getByLabel(label(t('stock.actual'))).fill('480')
  await inventory.getByLabel(label(t('stock.reason'))).fill('Недолив')
  await inventory.getByRole('button', { name: button(t('common.save')) }).click()
  await expectMessage(page, t('stock.inventoryDone', { difference: -20 }))
  await expect(row(page.getByTestId('stock-balances'), warehouseName)).toContainText('480')

  // Надходження з файлу: розпізнаний рядок — у таблицю вікна, невідома позиція — у список помилок
  await page.getByRole('button', { name: button(t('stock.receipt')) }).click()
  const fromFile = dialog(page)
  await choose(page, fromFile.getByLabel(label(t('stock.warehouse'))), warehouseName)
  const csv = `Позиція;Кількість;Коментар\nДизельне паливо (diesel);100;з файлу\nНевідома позиція;1;\n`
  await fromFile.locator('input[type=file]').setInputFiles({ name: 'receipt.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) })
  await expect(fromFile.getByTestId('receipt-file-errors')).toContainText('Невідома позиція')
  await expect(fromFile.getByPlaceholder(t('stock.quantity'))).toHaveCount(1)
  await expect(fromFile.getByPlaceholder(t('stock.quantity'))).toHaveValue('100')
  await submitAndClose(fromFile, button(t('common.save')))
  await expect(row(page.getByTestId('stock-balances'), warehouseName)).toContainText('580')

  // Рухи: надходження з документом і інвентаризація
  await tab(page, t('stock.movements'))
  const movements = page.getByTestId('stock-movements')
  await expect(row(movements, `ТТН-${s.run}`)).toContainText(t('stock.kinds.receipt'))
  await expect(row(movements, 'Недолив')).toContainText(t('stock.kinds.inventory'))
  await page.context().close()

  // Виконавець складу не бачить
  const driller = await as(browser, 'driller')
  await expect(driller.getByRole('menuitem', { name: t('nav.stock') })).toHaveCount(0)
  await driller.context().close()
})

test('13.12 переміщення зі складу проєкту на центральний з розбіжністю, заявка', async ({ browser }) => {
  const s = state()
  const warehouseName = `Склад ${s.run}`
  const page = await as(browser, 'manager')
  await page.goto('/stock')
  await tab(page, t('stock.transfers'))
  await page.getByTestId('transfer-new').click()
  const form = dialog(page)
  await choose(page, form.getByLabel(label(t('stock.from'))), warehouseName)
  await choose(page, form.getByLabel(label(t('stock.to'))), t('stock.central'))
  await choose(page, form.locator('.ant-select').filter({ hasText: t('reports.item') }).first(), 'Дизельне паливо')
  await form.getByPlaceholder(t('stock.quantity')).fill('200')
  await submitAndClose(form, button(t('stock.send')))
  const transfer = row(page.getByTestId('stock-transfers'), warehouseName)
  await expect(transfer).toContainText(t('stock.transferStatus.sent'))

  // Отримано 190 з 200: причина обов'язкова, менеджеру — задача
  await transfer.getByRole('button', { name: t('stock.receive') }).click()
  const receive = dialog(page)
  await receive.getByPlaceholder(t('stock.receivedQuantity')).fill('190')
  await receive.getByPlaceholder(t('stock.discrepancyReason')).fill('Пролито')
  await receive.getByRole('button', { name: button(t('stock.receive')) }).click()
  await expectMessage(page, t('stock.receivedWithDiscrepancy'))
  await tab(page, t('stock.balances'))
  await expect(row(page.getByTestId('stock-balances'), warehouseName)).toContainText('380')

  // Заявка на склад проєкту
  await tab(page, t('stock.requests'))
  await page.getByTestId('request-new').click()
  const request = dialog(page)
  await choose(page, request.getByLabel(label(t('stock.requestWarehouse'))), warehouseName)
  // Відповідальний (за замовчуванням — комірник / менеджер проєкту); заявка створює задачу на нього
  await choose(page, request.getByLabel(label(t('stock.requestAssignee'))), /\S/)
  await choose(page, request.locator('.ant-select').filter({ hasText: t('reports.item') }).first(), 'Дизельне паливо')
  await request.getByPlaceholder(t('stock.quantity')).fill('50')
  await submitAndClose(request, button(t('common.save')))
  await expect(row(page.getByTestId('stock-requests'), warehouseName)).toContainText(t('stock.requestStatus.created'))
  await expect(row(page.getByTestId('stock-requests'), warehouseName).getByTestId('request-task')).toBeVisible()
  await page.context().close()
})

test('13.15 прогноз: мінімальний залишок → «Увага» і заявка з рекомендованою кількістю', async ({ browser }) => {
  const s = state()
  const warehouseName = `Склад ${s.run}`
  const page = await as(browser, 'manager')
  await page.goto('/stock')
  await tab(page, t('stock.forecast'))
  const forecast = page.getByTestId('stock-forecast')
  const line = row(forecast, warehouseName)
  await expect(line).toContainText(t('stock.forecastStatus.ok'))
  await line.getByRole('button', { name: t('stock.configure') }).click()
  const policy = dialog(page)
  await policy.getByLabel(label(t('stock.minQuantity'))).fill('1000')
  await policy.getByRole('checkbox').check()
  await submitAndClose(policy, button(t('common.save')))
  await expect(row(forecast, warehouseName)).toContainText(t('stock.forecastStatus.warning'))
  // 1000 − 380 = 620
  await row(forecast, warehouseName).getByRole('button', { name: t('stock.requestN2', { quantity: 620, unit: 'l' }) }).click()
  const request = dialog(page)
  await expect(request.getByPlaceholder(t('stock.quantity'))).toHaveValue('620')
  await choose(page, request.getByLabel(label(t('stock.requestAssignee'))), /\S/)
  await submitAndClose(request, button(t('common.save')))
  await page.context().close()
})

test('13.18 давальницькі матеріали: надходження від замовника, портал «Мої матеріали»', async ({ browser }) => {
  const s = state()
  const warehouseName = `Склад ${s.run}`
  const page = await as(browser, 'manager')
  await page.goto('/stock')
  await page.getByRole('button', { name: button(t('stock.receipt')) }).click()
  const receipt = dialog(page)
  await choose(page, receipt.getByLabel(label(t('stock.warehouse'))), warehouseName)
  await choose(page, receipt.getByLabel(label(t('stock.owner'))), s.customerName)
  await choose(page, receipt.locator('.ant-select').filter({ hasText: t('reports.item') }).first(), 'Дизельне паливо')
  await receipt.getByPlaceholder(t('stock.quantity')).fill('30')
  await submitAndClose(receipt, button(t('common.save')))
  await expect(page.getByTestId('stock-balances').locator('.ant-table-row').filter({ hasText: s.customerName })).toContainText('30')
  await page.context().close()

  const client = await as(browser, 'clientRep')
  await client.getByRole('menuitem', { name: t('nav.materials') }).click()
  await expect(client.getByTestId('portal-balances')).toContainText('30')
  await expect(client.getByTestId('portal-movements')).toContainText(t('stock.kinds.receipt'))
  await client.context().close()
})

test('13.20 паливо: норма на буровій, звіт «норма / факт»', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await page.goto('/stock')
  await tab(page, t('fuel.tab'))
  await expect(page.getByTestId('fuel-report')).toBeVisible()

  // Норма на одиницю (бурова проєкту): 10 л/мотогод, допуск за замовчуванням 15 %
  await page.getByRole('button', { name: button(t('fuel.newNorm')) }).click()
  const form = dialog(page)
  await form.getByText(t('fuel.targetAsset'), { exact: true }).click()
  // Підпис поля збігається з перемикачем «Тип / одиниця» — у вікні один список
  await choose(page, form.locator('.ant-select'), s.rig)
  await form.getByLabel(label(t('fuel.litersPerHour'))).fill('10')
  await submitAndClose(form, button(t('common.save')))
  const norm = row(page.getByTestId('fuel-norms'), s.rig)
  await expect(norm).toContainText('10')
  await expect(norm).toContainText('15')
  await page.context().close()
})

test('13.22 серійні одиниці: надходження з автономерами, встановлення на бурову, зняття на списання', async ({ browser }) => {
  const s = state()
  const warehouseName = `Склад ${s.run}`
  const page = await as(browser, 'manager')
  await page.goto('/stock')

  // Надходження 2 коронок HQ: номери «Згенерувати» за кількістю
  await page.getByRole('button', { name: button(t('stock.receipt')) }).click()
  const receipt = dialog(page)
  await choose(page, receipt.getByLabel(label(t('stock.warehouse'))), warehouseName)
  await choose(page, receipt.locator('.ant-select').filter({ hasText: t('reports.item') }).first(), 'Коронка HQ')
  await receipt.getByPlaceholder(t('stock.quantity')).fill('2')
  await receipt.getByRole('button', { name: button(t('stock.generateSerials')) }).click()
  await expect(receipt.getByTestId('receipt-serials')).toContainText('BIT_HQ-')
  await submitAndClose(receipt, button(t('common.save')))

  // Вкладка «Серійні»: встановити першу на бурову проєкту
  await tab(page, t('stock.serialsTab'))
  const serials = page.getByTestId('stock-serials')
  const first = row(serials, /BIT_HQ-\d{4}/)
  const serialNo = ((await first.locator('td').first().textContent()) ?? '').trim()
  await first.getByRole('button', { name: button(t('stock.serialInstall')) }).click()
  const install = dialog(page)
  await choose(page, install.getByLabel(label(t('stock.serialAsset'))), s.rig)
  await submitAndClose(install, button(t('common.save')))
  await expect(row(serials, serialNo)).toContainText(t('stock.serialStatus.installed'))
  await expect(row(serials, serialNo)).toContainText(s.rig)

  // Зняти: знос — списано, в історії номера всі кроки
  await row(serials, serialNo).getByRole('button', { name: button(t('stock.serialRemove')) }).click()
  const remove = dialog(page)
  await remove.getByText(t('stock.serialWornOut'), { exact: true }).click()
  await remove.getByLabel(label(t('stock.reason'))).fill('Знос матриці')
  await submitAndClose(remove, button(t('common.save')))
  await expect(row(serials, serialNo)).toHaveCount(0)
  await page.locator('.ant-segmented-item').filter({ hasText: t('stock.serialStatus.written_off') }).click()
  await row(serials, serialNo).getByRole('button', { name: serialNo }).click()
  const history = page.getByTestId('serial-history')
  await expect(history).toContainText(t('stock.serialEvent.receipt'))
  await expect(history).toContainText(t('stock.serialEvent.install'))
  await expect(history).toContainText(t('stock.serialEvent.write_off'))
  await page.context().close()
})
