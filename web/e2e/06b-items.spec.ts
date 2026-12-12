import { expect, test } from '@playwright/test'
import fs from 'node:fs'
import { t } from './support/i18n.ts'
import { openBoard, shiftCell, timeRow } from './support/shifts.ts'
import { state } from './support/state.ts'
import { as, button, choose, dialog, expectMessage, label, row } from './support/ui.ts'

// Розділ 12 регресійного плану: елементи (зразки керна з шаблону) — з рапорту, реєстр, картка, експорт, портал.
// Рапорт — сьогоднішня зміна з тесту 6.24 (чернетка, один рядок CLR 07:00–19:00): не зачіпає розділи 7–10.
test.describe.configure({ mode: 'serial' })

test('12.1–12.3 зразок керна в рапорті: довідник порід, рядок журналу, номер S-001', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  const today = new Date()
  await openBoard(page, today)
  await shiftCell(page, today).click()
  await dialog(page).getByRole('button', { name: t('reports.open') }).click()
  const report = dialog(page)
  const section = report.getByTestId('report-items')
  await expect(section).toBeVisible()

  await section.getByRole('button', { name: button(t('items.new')) }).click()
  const modal = dialog(page)
  await choose(page, modal.getByLabel(label(t('items.type'))), 'Зразок керна')
  await choose(page, modal.getByLabel(label(t('items.service'))), s.hole1)
  await choose(page, modal.getByLabel(label(t('items.timeRow'))), /^07:00–19:00/)
  await modal.getByLabel(label('Глибина від')).fill('12')
  await modal.getByLabel(label('Глибина до')).fill('13.5')
  // Довідник з ієрархією: категорія → порода
  await modal.getByLabel(label('Порода')).click()
  const tree = page.locator('.ant-select-dropdown:not(.ant-select-dropdown-hidden)').last()
  // Дерево розгорнуте одразу: обираємо породу без кліку по категорії
  await tree.getByRole('treeitem', { name: 'Граніт', exact: true }).click()
  await modal.getByRole('button', { name: t('common.save') }).click()
  await expect(section.getByRole('row')).toHaveCount(2)
  await expect(timeRow(report, 0).getByTestId('row-items-0')).toHaveText(t('items.inRow', { count: 1 }))

  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expectMessage(page, t('common.saved'))
  await expect(section).toContainText('S-001')
  await expect(section).toContainText('Граніт')
  await page.context().close()
})

test('12.4–12.6 сторінка «Елементи»: фільтр, картка з історією, експорт CSV', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await page.goto('/items')
  await choose(page, page.getByTestId('items-type'), 'Зразок керна')
  const table = page.getByTestId('items-table')
  const line = row(table, 'S-001')
  await expect(line).toContainText(s.hole1)
  await expect(line).toContainText('Магматичні / Граніт')

  await line.click()
  const card = page.getByTestId('item-card')
  await expect(card).toContainText(s.projectCode)
  await expect(card).toContainText(t('items.actions.create'))
  await expect(card).toContainText('Магматичні / Граніт')
  await page.keyboard.press('Escape')

  const [download] = await Promise.all([page.waitForEvent('download'), page.getByRole('button', { name: button('CSV') }).click()])
  const csv = fs.readFileSync(await download.path(), 'utf8')
  expect(csv).toContain('S-001')
  expect(csv).toContain('Магматичні / Граніт')
  await page.context().close()
})

test('12.7 портал: замовник бачить зразки керна свого проєкту без права зміни', async ({ browser }) => {
  const page = await as(browser, 'clientRep')
  await page.goto('/items')
  const line = row(page.getByTestId('items-table'), 'S-001')
  await expect(line).toBeVisible()
  await line.click()
  await expect(page.getByTestId('item-card')).toBeVisible()
  await expect(dialog(page).getByRole('button', { name: t('items.edit') })).toHaveCount(0)
  await page.context().close()
})
