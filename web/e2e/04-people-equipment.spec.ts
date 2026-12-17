import { expect, test } from '@playwright/test'
import { t } from './support/i18n.ts'
import { PASSWORD, PEOPLE, type Person, phone, save, state } from './support/state.ts'
import { openBoard } from './support/shifts.ts'
import { as, button, choose, dialog, expectMessage, firstOfLastMonth, openProject, pickDate, row, tab, label, submitAndClose } from './support/ui.ts'

// Розділ 4 регресійного плану: люди (користувачі), призначення людей і обладнання, послуги.
test.describe.configure({ mode: 'serial' })

const CREW: { person: Person; position: string; login: boolean }[] = [
  { person: 'supervisor', position: 'Супервайзер', login: true },
  { person: 'driller', position: 'Бурильник', login: true },
  { person: 'helper', position: 'Помічник бурильника', login: false },
]

test('4.1–4.2 менеджер додає людей у «Користувачах»: з входом і помічника без телефону', async ({ browser }) => {
  const page = await as(browser, 'manager')
  await page.goto('/users')
  for (const { person, position, login } of CREW) {
    await page.getByRole('button', { name: t('personnel.add') }).click()
    const form = dialog(page)
    await form.getByLabel(label(t('customers.fullName'))).fill(PEOPLE[person].name)
    await choose(page, form.getByLabel(label(t('personnel.position'))), position)
    // Роль за замовчуванням — «Виконавець»
    await expect(form.getByTestId('add-person-role')).toContainText(t('roles.worker'))
    if (login) {
      await form.getByLabel(label(t('customers.phone'))).fill(phone(person))
      await form.getByLabel(label(t('customers.initialPassword'))).fill(PASSWORD)
    }
    await submitAndClose(form, t('common.save'))
    await expect(row(page, PEOPLE[person].name)).toContainText(position)
    await expect(row(page, PEOPLE[person].name)).toContainText(t(login ? 'users.loginStates.ok' : 'users.loginStates.no_phone'))
  }
  // Картка помічника: профіль і кнопка «Додати телефон»
  await row(page, PEOPLE.helper.name).getByText(PEOPLE.helper.name).click()
  const card = dialog(page)
  await expect(card.getByTestId('user-open-login')).toContainText(t('users.addPhone'))
  await expect(card.getByRole('tab', { name: t('personnel.assignments') })).toBeVisible()
  await page.context().close()
})

test('4.3–4.4 призначення людей і обладнання (робочої одиниці) на проєкт', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)

  await tab(page, t('projects.tabs.people'))
  for (const { person } of CREW) {
    await page.getByRole('button', { name: t('assignments.assignPerson') }).click()
    const form = dialog(page)
    await choose(page, form.getByLabel(label(t('assignments.person'))), PEOPLE[person].name)
    await pickDate(form.getByLabel(label(t('assignments.from'))), firstOfLastMonth())
    await submitAndClose(form, t('common.save'))
    await expect(row(page, PEOPLE[person].name)).toBeVisible()
  }

  // Крок Г2: супервайзер — у відповідальних проєкту (посада роль не дає)
  await tab(page, t('projects.tabs.general'))
  const panel = page.getByRole('tabpanel').filter({ visible: true }).first()
  await choose(page, panel.getByTestId('project-supervisors'), PEOPLE.supervisor.name)
  await page.keyboard.press('Escape')
  await panel.getByTestId('project-responsibles-save').click()
  await expectMessage(page, t('common.saved'))
  await tab(page, t('projects.tabs.people'))
  await expect(row(page, PEOPLE.supervisor.name)).toContainText(t('personnel.projectRoles.supervisor'))

  await tab(page, t('projects.tabs.equipment'))
  for (const code of [s.rig, s.truck]) {
    await page.getByRole('button', { name: t('assignments.assignEquipment') }).click()
    const form = dialog(page)
    await choose(page, form.getByLabel(label(t('assignments.equipment'))), code)
    await pickDate(form.getByLabel(label(t('assignments.from'))), firstOfLastMonth())
    await submitAndClose(form, t('common.save'))
  }
  await expect(row(page, s.rig)).toContainText(t('assets.primary'))

  // Задачі «Бурова на проєкті» більше немає: задачі змін створює зміна
  await tab(page, t('projects.tabs.tasks'))
  await expect(page.getByText(/Бурова на проєкті/)).toHaveCount(0)
  await page.context().close()
})

test('4.5 свердловини з головними задачами', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)
  await tab(page, t('projects.tabs.services'))
  // Номер присвоює система (префікс типу + порядковий номер); назва — своя
  const names = [`Свердловина ${s.run}-1`, `Свердловина ${s.run}-2`]
  for (const name of names) {
    await page.getByRole('button', { name: /Нова послуга/ }).click()
    const form = dialog(page)
    await expect(form.getByLabel(label(t('services.code')))).toBeDisabled()
    await form.getByLabel(label(t('assets.name'))).fill(name)
    await form.getByLabel(label('Проєктна глибина')).fill('300')
    await submitAndClose(form, t('common.save'))
    await expect(row(page, name)).toContainText(t('services.status.planned'))
  }
  const projectId = /\/projects\/([0-9a-f-]{36})/.exec(page.url())![1]
  const services = (await (await page.request.get(`/api/v1/projects/${projectId}/services`)).json()) as { code: string; name?: string }[]
  const codes = names.map((name) => services.find((x) => x.name === name)!.code)
  expect(codes[0]).toMatch(/^[A-ZА-ЯІЇЄҐ0-9]+-001$/)
  expect(codes[1]).toMatch(/-002$/)
  save({ hole1: codes[0], hole2: codes[1] })
  await page.context().close()
})

test('4.6 бурильник: без замовників і користувачів', async ({ browser }) => {
  const page = await as(browser, 'driller')
  await expect(page.getByTestId('header-role')).toContainText(t('roles.worker'))
  await expect(page.getByRole('menuitem', { name: t('nav.customers') })).toHaveCount(0)
  await expect(page.getByRole('menuitem', { name: t('nav.users') })).toHaveCount(0)
  await page.context().close()
})

test('4.10 коди операцій проєкту: новий проєкт порожній, менеджер додає; супервайзер лише бачить', async ({ browser }) => {
  const page = await as(browser, 'manager')
  await openProject(page, state().projectCode)
  await tab(page, t('projects.tabs.codes'))
  const panel = page.getByRole('tabpanel').filter({ visible: true }).first()
  await expect(panel).toContainText(t('projectCodes.empty'))
  // Спершу один код вибором, потім решту — «Додати всі»
  await choose(page, panel.getByTestId('project-codes-select'), /^DRL · /, 'DRL')
  await page.keyboard.press('Escape')
  await panel.getByRole('button', { name: button(t('projectCodes.add')) }).click()
  await expect(row(panel, /^DRL/)).toBeVisible()
  await panel.getByRole('button', { name: button(t('projectCodes.addAll')) }).click()
  await expect(row(panel, /^MAINT/)).toBeVisible()
  await page.context().close()

  const supervisor = await as(browser, 'supervisor')
  await openProject(supervisor, state().projectCode)
  await tab(supervisor, t('projects.tabs.codes'))
  const view = supervisor.getByRole('tabpanel').filter({ visible: true }).first()
  await expect(row(view, /^DRL/)).toBeVisible()
  await expect(view.getByRole('button', { name: button(t('projectCodes.addAll')) })).toHaveCount(0)
  await supervisor.context().close()
})

test('4.15 робоча одиниця: основна послуга в типі, послуга з одиницею — смуга в календарі', async ({ browser }) => {
  const s = state()
  // Тип «Бурова установка» виконує основну послугу «Буріння свердловини»
  const admin = await as(browser, 'admin')
  await admin.goto('/assets')
  await admin.getByRole('button', { name: t('assetTypes.title') }).click()
  const types = dialog(admin)
  await row(types, 'Бурова установка').getByRole('button', { name: t('common.edit') }).click()
  await expect(types.getByTestId('unit-services')).toContainText('Буріння свердловини')
  await admin.context().close()

  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)
  await tab(page, t('projects.tabs.services'))
  const unitName = `Свердловина ${s.run}-U`
  await page.getByRole('button', { name: /Нова послуга/ }).click()
  const form = dialog(page)
  await form.getByLabel(label(t('assets.name'))).fill(unitName)
  await form.getByLabel(label('Проєктна глибина')).fill('300')
  await choose(page, form.getByTestId('service-unit'), s.rig)
  // З одиницею дати обов'язкові
  await form.getByRole('button', { name: t('common.save') }).click()
  await expect(form.getByText(t('validation.required')).first()).toBeVisible()
  const start = new Date()
  start.setDate(start.getDate() + 10)
  const end = new Date(start)
  end.setDate(end.getDate() + 1)
  await pickDate(form.getByLabel(label(t('services.plannedStart'))), start)
  await pickDate(form.getByLabel(label(t('services.plannedEnd'))), end)
  await submitAndClose(form, t('common.save'))
  await expect(row(page, unitName)).toContainText(s.rig)

  const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
  const projects = (await (await page.request.get('/api/v1/projects')).json()) as { id: string; code: string }[]
  const projectId = projects.find((p) => p.code === s.projectCode)!.id
  const services = (await (await page.request.get(`/api/v1/projects/${projectId}/services`)).json()) as {
    id: string
    code: string
    name?: string
  }[]
  const created = services.find((x) => x.name === unitName)!
  const serviceId = created.id
  const code = created.code
  try {
    const plan = await (await page.request.get(`/api/v1/projects/${projectId}/plan?from=${iso(start)}&to=${iso(end)}`)).json()
    expect((plan.items as { serviceCode: string; assetCode: string }[]).some((i) => i.serviceCode === code && i.assetCode === s.rig)).toBeTruthy()
  } finally {
    // Послуга не потрібна іншим розділам: скасувати (смуга лишається в календарі як «Скасована»)
    expect((await page.request.post(`/api/v1/services/${serviceId}/cancel`, { data: { reason: 'e2e 4.15' } })).ok()).toBeTruthy()
  }
  // Скасовану смугу можна відкрити: картка послуги лише для перегляду
  await openBoard(page, start)
  const bar = page.getByTestId(`plan-${s.rig}-${code}`)
  await expect(bar).toHaveAttribute('data-status', 'cancelled')
  await bar.click()
  // Назва — у полі (value), тож шукаємо за номером у заголовку
  const card = page.getByRole('dialog').filter({ hasText: code })
  await expect(card).toBeVisible()
  await expect(card.getByTestId('service-name')).toHaveValue(unitName)
  await expect(card.getByRole('button', { name: t('common.save') })).toHaveCount(0)
  await page.context().close()
})

test('4.18 імпорт послуг з Excel: перевірка рядків, створення', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)
  await tab(page, t('projects.tabs.services'))
  await page.getByTestId('services-import').click()
  const modal = dialog(page)
  await choose(page, modal.getByTestId('service-import-type'), 'Буріння свердловини')
  const name = `Імпорт ${s.run}`
  const csv = `Назва;Проєктна глибина;Типорозмір\n${name};100;HQ\nПомилка ${s.run};100;ZZ\n`
  await modal.locator('input[type=file]').setInputFiles({ name: 'services.csv', mimeType: 'text/csv', buffer: Buffer.from(csv) })
  const preview = page.getByRole('dialog').filter({ hasText: t('import.previewTitle') })
  await expect(preview).toContainText(t('import.created', { count: 1 }))
  await expect(preview).toContainText(t('import.failed', { count: 1 }))
  await expect(row(preview.getByTestId('import-preview'), `Помилка ${s.run}`)).toContainText('Типорозмір')
  await preview.getByTestId('import-apply').click()
  await expectMessage(page, t('import.servicesDone', { count: 1 }))
  await expect(row(page, name)).toBeVisible()

  // Послуга не потрібна іншим розділам — скасувати
  const projects = (await (await page.request.get('/api/v1/projects')).json()) as { id: string; code: string }[]
  const projectId = projects.find((p) => p.code === s.projectCode)!.id
  const services = (await (await page.request.get(`/api/v1/projects/${projectId}/services`)).json()) as { id: string; name?: string }[]
  const imported = services.find((x) => x.name === name)!
  expect((await page.request.post(`/api/v1/services/${imported.id}/cancel`, { data: { reason: 'e2e 4.18' } })).ok()).toBeTruthy()
  await page.context().close()
})
