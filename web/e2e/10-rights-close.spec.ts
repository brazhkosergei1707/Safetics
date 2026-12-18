import { expect, test } from '@playwright/test'
import { t } from './support/i18n.ts'
import { PEOPLE, state } from './support/state.ts'
import { iso, ui } from './support/shifts.ts'
import { as, choose, dialog, expectMessage, label, openProject, pickDate, row, submitAndClose, tab } from './support/ui.ts'

// Розділи 10–11 регресійного плану: вибіркові права й закриття проєкту.
// 10.4 (представник іншого замовника) і 10.5 (адмін без «Люди», покрито 2.3) — вручну / в інших тестах.
test.describe.configure({ mode: 'serial' })

test('10.1–10.3 менеджер не бачить чужого проєкту; бурильник — лише свої задачі, без замовників', async ({ browser }) => {
  const s = state()
  const manager = await as(browser, 'manager')
  await manager.goto('/projects')
  await expect(row(manager, s.projectCode)).toBeVisible()
  await expect(manager.locator('.ant-table-row').filter({ hasText: s.otherProjectCode })).toHaveCount(0)
  await manager.context().close()

  const driller = await as(browser, 'driller')
  await driller.goto('/my-tasks')
  await expect(driller.getByText(/^Змінний рапорт: /).first()).toBeVisible()
  // Головні задачі свердловин — не на бурильнику
  await expect(driller.getByText(new RegExp(s.hole1))).toHaveCount(0)
  await expect(driller.getByRole('menuitem', { name: t('nav.customers') })).toHaveCount(0)
  await driller.context().close()
})

test('10.6 ролі: адмін дає «Менеджеру» створення замовників і забирає назад', async ({ browser }) => {
  const toggle = async (checked: boolean) => {
    const admin = await as(browser, 'admin')
    await admin.goto('/users?tab=roles')
    await admin.getByTestId('role-manager').click()
    const drawer = dialog(admin)
    // Дозволи — списком: додати рядок з тих, яких немає; прибрати — кнопкою в рядку
    const name = t('permissions.client_create.name')
    const line = row(drawer.getByTestId('role-permissions'), name)
    const present = (await line.count()) > 0
    if (checked && !present) await choose(admin, drawer.getByTestId('role-permission-add'), name)
    if (!checked && present) await line.getByRole('button', { name: t('common.delete') }).click()
    await expect(row(drawer.getByTestId('role-permissions'), name)).toHaveCount(checked ? 1 : 0)
    await drawer.getByRole('button', { name: t('common.save'), exact: true }).click()
    await expectMessage(admin, t('rolesAdmin.saved'))
    await admin.context().close()
  }

  await toggle(true)
  // Новий вхід — нові дозволи
  let manager = await as(browser, 'manager')
  await manager.goto('/customers')
  await expect(manager.getByRole('button', { name: t('customers.add') })).toBeVisible()
  await manager.context().close()

  await toggle(false)
  manager = await as(browser, 'manager')
  await manager.goto('/customers')
  await expect(manager.getByText(state().customerName).first()).toBeVisible()
  await expect(manager.getByRole('button', { name: t('customers.add') })).toHaveCount(0)
  await manager.context().close()
})

test('10.7 послуга в проєкті без замовника: замовник обов’язковий, новий — з форми; послуги й задачі замовника', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'head')
  // Постійний проєкт без замовника — через API (поля проєкту перевіряє розділ 3)
  const code = `${s.projectCode}-P`
  const created = await page.request.post('/api/v1/projects', {
    data: {
      code,
      name: `Постійний ${s.run}`,
      timeZone: 'Europe/Kyiv',
      startDate: iso(new Date()),
      shifts: [{ code: 'day', name: 'День', start: '08:00', durationMinutes: 720 }],
    },
  })
  expect(created.status()).toBe(201)
  await openProject(page, code)
  await tab(page, t('projects.tabs.services'))
  await page.getByRole('button', { name: /Нова послуга/ }).click()
  const form = dialog(page)
  await form.getByLabel(label(t('assets.name'))).fill(`W-${s.run}`)
  await form.getByLabel(label('Проєктна глибина')).fill('120')
  await form.getByRole('button', { name: t('common.save') }).click()
  await expect(form.getByText(t('validation.required')).first()).toBeVisible()

  const client = `Клієнт ${s.run}`
  await choose(page, form.getByLabel(label(t('projects.customer'))), t('services.newCustomer', { name: client }), client)
  await submitAndClose(form, t('common.save'))
  await expect(row(page, `W-${s.run}`)).toBeVisible()

  // «Замовники» → новий замовник → його послуга → задачі послуги
  await page.goto('/customers')
  await row(page, client).getByText(client).click()
  const services = dialog(page).getByTestId('customer-services')
  await expect(services).toContainText(`W-${s.run}`)
  await services.getByText(`W-${s.run}`).click()
  await expect(dialog(page).getByTestId('customer-service-tasks')).toContainText(/-00\d /)
  await page.context().close()
})

test('11.1–11.3 закриття проєкту: дата завершення, відкриті задачі, звільнення людей і обладнання', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'head')
  await openProject(page, s.projectCode)
  await page.getByRole('button', { name: t('projects.close') }).click()
  // Дата завершення — сьогодні (є сьогоднішня зміна з 6.24)
  const modal = dialog(page)
  await expect(modal.getByLabel(label(t('projects.closeEndDate')))).toBeVisible()
  await modal.getByRole('button', { name: t('projects.close') }).click()

  // 11.3 Відкриті задачі не дають закрити: скасувати всі з коментарем
  const tasks = page.getByTestId('open-tasks')
  await expect(tasks.locator('.ant-table-row').first()).toBeVisible()
  await expect(modal.getByRole('button', { name: t('projects.close') })).toBeDisabled()
  await modal.getByLabel(t('projects.cancelAllComment')).fill('Проєкт завершено')
  await modal.getByRole('button', { name: t('projects.cancelAll') }).click()
  await page.locator('.ant-popover:not(.ant-popover-hidden) .ant-popconfirm-buttons .ant-btn-primary').last().click()
  await expect(tasks).toContainText(t('projects.noOpenTasks'))
  await modal.getByRole('button', { name: t('projects.close') }).click()
  await expect(page.getByText(t('projects.status.closed')).first()).toBeVisible()

  // Призначення закінчились у день завершення
  const today = new Date()
  await tab(page, t('projects.tabs.people'))
  // Типово — лише поточні й заплановані; закінчені — у «Усі»
  await page.getByRole('tabpanel').filter({ visible: true }).getByText(t('assignments.history'), { exact: true }).click()
  await expect(row(page, PEOPLE.driller.name)).toContainText(ui(today))

  // Бурову можна призначити на інший проєкт з наступного дня
  const tomorrow = new Date()
  tomorrow.setDate(tomorrow.getDate() + 1)
  await openProject(page, s.otherProjectCode)
  await tab(page, t('projects.tabs.equipment'))
  await page.getByRole('button', { name: t('assignments.assignEquipment') }).click()
  const form = dialog(page)
  // Спершу дата: від неї залежить список вільного обладнання (зміна дати скидає вибір)
  await pickDate(form.getByLabel(label(t('assignments.from'))), tomorrow)
  await choose(page, form.getByLabel(label(t('assignments.equipment'))), s.rig)
  await submitAndClose(form, t('common.save'))
  await expect(row(page, s.rig)).toBeVisible()
  await page.context().close()
})
