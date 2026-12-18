import { type APIRequestContext, type Browser, expect, test } from '@playwright/test'
import { t } from './support/i18n.ts'
import { PEOPLE, state } from './support/state.ts'
import {
  clickAndConfirm,
  day,
  expectStatus,
  fillTimeRow,
  iso,
  openBoard,
  openMyTask,
  rowTask,
  shiftCell,
  timeRow,
  typeDate,
} from './support/shifts.ts'
import { as, button, choose, dialog, expectMessage, label, openProject, row, submitAndClose, tab } from './support/ui.ts'

// Розділ 6 регресійного плану: змінний рапорт з інтервалами буріння в журналі часу.
// День 3 — повний рапорт у вебі, 4 — без чек-листа, 5 — у вебі із заповненням з попередньої зміни,
// 6 — через API (дані для перевірки замовником і місячного звіту), 7 — перевіряє супервайзер-погоджувач.
test.describe.configure({ mode: 'serial' })

test('6.1 рапорт не подається без чек-листа; чернетку зберегти можна', async ({ browser }) => {
  const page = await as(browser, 'driller')
  const report = await openMyTask(page, 'Змінний рапорт', day(4))
  await fillTimeRow(page, timeRow(report, 0), { to: '07:00', code: 'MAINT' })
  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expectMessage(page, t('common.saved'))
  await clickAndConfirm(report, t('reports.submit'))
  await expectMessage(page, t('apiErrors.checklist_required'))
  await page.context().close()
})

test('6.11 погоджувач рапорту: за замовчуванням супервайзер; змінений — і в наступних змінах', async ({ browser }) => {
  const page = await as(browser, 'manager')
  await openBoard(page, day(8))
  await shiftCell(page, day(3)).click()
  await dialog(page).getByText(/^#\d+ Змінний рапорт: /).click()
  const task = dialog(page)
  await expect(task.getByText(t('tasks.requiresApproval'))).toBeVisible()
  await expect(task).toContainText(PEOPLE.supervisor.name)
  // Замовник перевіряє рапорти в порталі (розділ 7)
  await choose(page, task.getByLabel(label(t('tasks.approver'))), PEOPLE.clientRep.name, PEOPLE.clientRep.name.slice(0, 6))
  await submitAndClose(task, t('common.save'))

  await page.keyboard.press('Escape')
  await shiftCell(page, day(4)).click()
  await dialog(page).getByText(/^#\d+ Змінний рапорт: /).click()
  await expect(dialog(page)).toContainText(PEOPLE.clientRep.name)
  await page.context().close()
})

test('6.2–6.8 журнал часу з інтервалами: задача й «від» підставляються, переїзд на іншу свердловину', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'driller')
  const report = await openMyTask(page, 'Змінний рапорт', day(3))

  // 6.2 Проміжок у журналі — помилка, подати не можна
  await fillTimeRow(page, timeRow(report, 0), { to: '12:00', code: 'MAINT' })
  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expect(report).toContainText(t('reports.errorsTitle'))
  await expect(report.getByRole('button', { name: t('reports.submit') })).toBeDisabled()

  // 6.3 Код буріння: задача свердловини підставилась, під рядком — інтервал
  const first = timeRow(report, 0)
  await fillTimeRow(page, first, { code: 'DRL' })
  await expect(rowTask(first)).toContainText(s.hole1)
  await expect(report).not.toContainText(t('reports.intervals'))
  // 6.4 Інтервал; другий рядок буріння — «від» з попереднього «до»
  await fillTimeRow(page, first, { depthFrom: 0, depthTo: 35.5, core: 34 })
  await expect(first).toContainText('35.5 m · 95.8%')
  await report.getByRole('button', { name: t('reports.addTime') }).click()
  const second = timeRow(report, 1)
  await expect(second.getByPlaceholder(t('reports.depthFrom'))).toHaveAttribute('aria-valuenow', '35.5')
  await fillTimeRow(page, second, { to: '15:00', depthTo: 50, core: 14 })

  // 6.6–6.7 Переїзд на TM-BH2: рядок буріння без глибин — попередження
  await report.getByRole('button', { name: t('reports.addTime') }).click()
  const third = timeRow(report, 2)
  await choose(page, third.getByRole('combobox').nth(1), s.hole2)
  await third.getByPlaceholder(t('reports.depthFrom')).fill('')
  await fillTimeRow(page, third, { to: '17:00' })
  await report.getByRole('button', { name: t('reports.addTime') }).click()
  await fillTimeRow(page, timeRow(report, 3), { to: '19:00', code: 'MAINT' })
  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expectMessage(page, t('common.saved'))
  await expect(report).toContainText('без інтервалу')

  await fillTimeRow(page, third, { depthFrom: 0, depthTo: 10, core: 9.5 })
  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expect(report).not.toContainText('без інтервалу')
  await expect(report).not.toContainText(t('reports.errorsTitle'))
  // Пробурено 35,5 + 14,5 + 10
  await expect(report.locator('.ant-statistic').first()).toContainText('60')

  // 6.8 Подати
  await clickAndConfirm(report, t('reports.submit'))
  await expectMessage(page, t('reports.submitted'))
  await expectStatus(report, t('reports.status.submitted'))
  await page.context().close()
})

test('6.9–6.10 наступна зміна: задача буріння й «від» — з попереднього рапорту; години й лічильники', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'driller')
  await passChecklist(page.request, day(5))
  const report = await openMyTask(page, 'Змінний рапорт', day(5))
  const first = timeRow(report, 0)
  await fillTimeRow(page, first, { to: '07:00', code: 'DRL' })
  const task = await rowTask(first).innerText()
  const expected = task.includes(s.hole1) ? '50' : '10'
  await expect(first.getByPlaceholder(t('reports.depthFrom'))).toHaveAttribute('aria-valuenow', expected)
  await fillTimeRow(page, first, { depthTo: Number(expected) + 12, core: 11.5 })
  // Оплачувані години рахуються одразу, ще до збереження: увесь журнал — буріння
  const shiftHours = /\((\d+(?:[.,]\d+)?) /.exec(await report.getByText(/\d{2}:\d{2} – \d{2}:\d{2}/).innerText())![1]
  await expect(report.getByTestId('report-billable')).toContainText(shiftHours)
  await expect(report.getByTestId('report-non-billable')).toContainText('0 ')
  // 6.10 Лічильники мотогодин зберігаються
  await report.getByPlaceholder(t('reports.meterStart')).first().fill('100')
  await report.getByPlaceholder(t('reports.meterEnd')).first().fill('112')
  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expectMessage(page, t('common.saved'))
  await expect(report.getByPlaceholder(t('reports.meterEnd')).first()).toHaveAttribute('aria-valuenow', '112')
  await clickAndConfirm(report, t('reports.submit'))
  await expectStatus(report, t('reports.status.submitted'))
  await page.context().close()

  // День 6 — через API, щоб у замовника й у місячному звіті було кілька рапортів
  const api = await as(browser, 'driller')
  await submitReportViaApi(api.request, day(6), 9)
  await api.context().close()
})

test('6.12 погоджувач-супервайзер: повертає й перевіряє рапорт, задача переходить між ним і бурильником', async ({ browser }) => {
  // День 7: погоджувач — супервайзер (через API), бурильник подає
  const manager = await as(browser, 'manager')
  await setReportApprover(manager.request, day(7), PEOPLE.supervisor.name)
  await manager.context().close()
  const api = await as(browser, 'driller')
  await submitReportViaApi(api.request, day(7), 4)
  await api.context().close()

  const supervisor = await as(browser, 'supervisor')
  let report = await openMyTask(supervisor, 'Змінний рапорт', day(7))
  await expect(report.getByTestId('report-approver')).toHaveText(PEOPLE.supervisor.name)
  // Точна назва: поруч є «Повернути в чернетку»
  await report.getByRole('button', { name: button(t('review.return')) }).click()
  const modal = dialog(supervisor)
  await modal.getByLabel(label(t('review.comment'))).fill('Уточніть керн')
  await submitAndClose(modal, button(t('review.return')))
  await expectMessage(supervisor, t('reports.returnedMessage'))
  await supervisor.context().close()

  // Повернуто — задача знову в бурильника
  const driller = await as(browser, 'driller')
  report = await openMyTask(driller, 'Змінний рапорт', day(7))
  await expectStatus(report, t('reports.status.returned'))
  await expect(report).toContainText('Уточніть керн')
  await expect(report.getByRole('button', { name: t('reports.approve') })).toHaveCount(0)
  await clickAndConfirm(report, t('reports.submit'))
  await expectStatus(report, t('reports.status.submitted'))
  await driller.context().close()

  const again = await as(browser, 'supervisor')
  report = await openMyTask(again, 'Змінний рапорт', day(7))
  await clickAndConfirm(report, t('reports.approve'))
  await expectMessage(again, t('reports.approvedMessage'))
  await expectStatus(report, t('reports.status.accepted'))
  await again.context().close()
})

test('6.15 задачі: фільтр за типом, задачі свердловини, чек-листи бурової', async ({ browser }) => {
  const page = await as(browser, 'manager')
  await openProject(page, state().projectCode)

  // Проєкт → Задачі: лише змінні рапорти
  await tab(page, t('projects.tabs.tasks'))
  await choose(page, page.getByTestId('tasks-type-filter'), 'Змінний рапорт')
  await page.keyboard.press('Escape')
  const rows = page.getByRole('tabpanel').filter({ visible: true }).locator('.ant-table-row')
  await expect(rows.first()).toBeVisible()
  await expect(rows.filter({ hasNotText: 'Змінний рапорт' })).toHaveCount(0)

  // Послуги → свердловина: першою головна задача, далі рапорти
  await tab(page, t('projects.tabs.services'))
  await page.getByRole('tabpanel').filter({ visible: true }).locator('.ant-table-row').filter({ hasText: state().hole1 }).locator('a').first().click()
  const serviceTasks = dialog(page).getByTestId('service-tasks')
  await expect(serviceTasks.locator('.ant-table-row').first()).toContainText(state().hole1)
  await expect(serviceTasks).toContainText('Змінний рапорт')
  // Задача рапорту відкривається поверх; з неї — назад до послуги
  // Назва — Typography.Link без href, тож не role=link: шукаємо за текстом
  await serviceTasks.getByText(/^Змінний рапорт: /).first().click()
  // Картка задачі — друга шухляда поверх послуги («Змінний рапорт» є й у списку задач послуги)
  await expect(page.getByRole('dialog').filter({ visible: true })).toHaveCount(2)
  await expect(dialog(page)).toContainText(t('reports.open'))
  // Закрити обидві картки (задачу й послугу) хрестиком: Escape приходить у картку з фокусом, а це може
  // бути нижня (послуга), і тоді верхня лишається відкритою
  const open = page.getByRole('dialog').filter({ visible: true })
  await expect(async () => {
    if ((await open.count()) > 0) await open.last().locator('.ant-drawer-close').dispatchEvent('click')
    await expect(open).toHaveCount(0, { timeout: 1_000 })
  }).toPass({ timeout: 10_000 })

  // Обладнання → бурова: лише чек-листи
  await tab(page, t('projects.tabs.equipment'))
  await page.getByTestId(`equipment-${state().rig}`).click()
  const drawer = dialog(page)
  await choose(page, drawer.getByTestId('equipment-tasks-type'), 'Чек-лист зміни')
  await page.keyboard.press('Escape')
  const checklists = drawer.locator('.ant-table-row')
  await expect(checklists.first()).toBeVisible()
  await expect(checklists.filter({ hasNotText: 'Чек-лист зміни' })).toHaveCount(0)
  await page.context().close()
})

test('6.36 «Мої задачі»: фільтри за типом, проєктом і статусом', async ({ browser }) => {
  const page = await as(browser, 'driller')
  await page.goto('/my-tasks')
  const rows = page.locator('.ant-table-row')
  await expect(rows.first()).toBeVisible()

  // Тип «Змінний рапорт» — лише рапорти
  await choose(page, page.getByTestId('my-tasks-type'), 'Змінний рапорт')
  await page.keyboard.press('Escape')
  await expect(rows.first()).toBeVisible()
  await expect(rows.filter({ hasNotText: 'Змінний рапорт' })).toHaveCount(0)

  // Проєкт сценарію
  await choose(page, page.getByTestId('my-tasks-project'), state().projectCode)
  await page.keyboard.press('Escape')
  await expect(rows.filter({ hasNotText: state().projectCode })).toHaveCount(0)

  // Статус «Завершена» — підвантажує закриті; лише чек-листи зміни (подані) — без відкритих
  // Фільтри скидаються з оновленням сторінки
  await page.reload()
  await choose(page, page.getByTestId('my-tasks-type'), 'Чек-лист зміни')
  await page.keyboard.press('Escape')
  await choose(page, page.getByTestId('my-tasks-status'), t('tasks.category.done'))
  await page.keyboard.press('Escape')
  await expect(rows.first()).toBeVisible()
  await expect(rows.filter({ hasNotText: 'Чек-лист зміни' })).toHaveCount(0)
  await page.context().close()
})

test('6.18 календар: факт з рапортів, план свердловини на бурову, дати послуги з плану', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)
  const projectId = /\/projects\/([0-9a-f-]{36})/.exec(page.url())![1]
  await tab(page, t('projects.tabs.calendar'))
  const panel = page.getByRole('tabpanel').filter({ visible: true })
  await panel.getByText(t('plan.month'), { exact: true }).click()
  await panel.getByRole('button', { name: t('plan.today'), exact: true }).click()
  await panel.getByRole('button', { name: t('plan.previous') }).click()

  // Факт: день 3 — свердловина 1 з рапорту
  await expect(panel.getByTestId(`fact-${s.rig}-${iso(day(3))}`)).toContainText(s.hole1)
  await expect(panel.getByTestId(`unplanned-${s.hole2}`)).toBeVisible()

  // «Не заплановані» → картка послуги поверх календаря
  await panel.getByTestId(`open-service-${s.hole2}`).click()
  await expect(dialog(page)).toContainText(s.hole2)
  const open = page.getByRole('dialog').filter({ visible: true })
  await expect(async () => {
    if ((await open.count()) > 0) await open.last().locator('.ant-drawer-close').dispatchEvent('click')
    await expect(open).toHaveCount(0, { timeout: 1_000 })
  }).toPass({ timeout: 10_000 })

  // План: клітинка дня 9 → форма з буровою й датою; свердловина 2 на дні 9–10
  await panel.getByTestId(`plan-cell-${s.rig}-${iso(day(9))}`).click({ position: { x: 6, y: 6 } })
  const form = dialog(page)
  await choose(page, form.getByLabel(label(t('plan.service'))), s.hole2)
  await typeDate(form.getByLabel(label(t('plan.endDate'))), day(10))
  await submitAndClose(form, t('common.save'))
  await expect(panel.getByTestId(`plan-${s.rig}-${s.hole2}`)).toBeVisible()
  await expect(panel.getByTestId(`unplanned-${s.hole2}`)).toHaveCount(0)

  // Планові дати послуги — з плану
  const services = (await (await page.request.get(`/api/v1/projects/${projectId}/services`)).json()) as {
    code: string
    plannedStart?: string
    plannedEnd?: string
    datesFromPlan: boolean
  }[]
  const hole2 = services.find((x) => x.code === s.hole2)!
  expect(hole2.plannedStart).toBe(iso(day(9)))
  expect(hole2.plannedEnd).toBe(iso(day(10)))
  expect(hole2.datesFromPlan).toBe(true)

  // Смуга — це задача послуги з обладнанням: картка задачі показує бурову й ті самі дати
  await panel.getByTestId(`plan-${s.rig}-${s.hole2}`).hover()
  await expect(page.getByRole('tooltip')).toContainText(s.hole2)
  await page.context().close()
})

test('6.26 календар персоналу: люди проєкту, бригади змін, задачі змін за перемикачем, фільтри, задача з клітинки', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)
  await tab(page, t('projects.tabs.calendar'))
  const panel = page.getByRole('tabpanel').filter({ visible: true })
  await panel.getByText(t('plan.viewPeople'), { exact: true }).click()
  await panel.getByText(t('plan.month'), { exact: true }).click()
  await panel.getByRole('button', { name: t('plan.today'), exact: true }).click()
  await panel.getByRole('button', { name: t('plan.previous') }).click()
  const grid = panel.getByTestId('people-grid')

  // Рядки — люди проєкту з посадою; помбур без входу
  await expect(grid.getByTestId(`person-${PEOPLE.driller.name}`)).toContainText('Бурильник')
  await expect(grid.getByTestId(`person-${PEOPLE.helper.name}`)).toContainText(t('plan.noLogin'))
  // Факт: бурильник у бригаді зміни дня 3
  await expect(grid.getByTestId(`crew-${PEOPLE.driller.name}-${iso(day(3))}`)).toContainText(s.rig)

  // Задачі змін — лише за перемикачем
  await expect(grid.getByText(/Чек-лист зміни/)).toHaveCount(0)
  await panel.getByTestId('people-shift-tasks').click()
  await expect(grid.getByText(/Чек-лист зміни/).first()).toBeVisible()
  await panel.getByTestId('people-shift-tasks').click()
  await expect(grid.getByText(/Чек-лист зміни/)).toHaveCount(0)

  // Фільтр за іменем (ім'я, а не прізвище: «Помбуренко» містить «буренко»)
  const search = panel.getByPlaceholder(t('plan.searchName'))
  await search.fill(PEOPLE.driller.name.split(' ')[0])
  await expect(grid.getByTestId(`person-${PEOPLE.helper.name}`)).toHaveCount(0)
  await expect(grid.getByTestId(`person-${PEOPLE.driller.name}`)).toBeVisible()
  await search.fill('')

  // Фільтр за посадою
  await choose(page, panel.getByTestId('people-positions'), 'Супервайзер')
  await page.keyboard.press('Escape')
  await expect(grid.getByTestId(`person-${PEOPLE.driller.name}`)).toHaveCount(0)
  await expect(grid.getByTestId(`person-${PEOPLE.supervisor.name}`)).toBeVisible()

  // Клік на порожній день → тип задачі → нова задача на супервайзера з цією датою
  const date = day(26)
  const cell = grid.getByTestId(`pcell-${PEOPLE.supervisor.name}-${iso(date)}`)
  const box = await cell.boundingBox()
  await cell.click({ position: { x: 6, y: box!.height - 6 } })
  await dialog(page).getByTestId('ptype-general').click()
  const drawer = dialog(page)
  await expect(drawer).toContainText(PEOPLE.supervisor.name)
  const title = `Інструктаж ${s.run}`
  // Нова задача — без поля «Назва»: сервер називає її «тип + номер»
  await expect(drawer.getByLabel(label(t('tasks.title')))).toHaveCount(0)
  await drawer.getByRole('button', { name: t('common.save') }).click()
  await expectMessage(page, t('common.saved'))
  // Шухляда показує створену задачу: назву «тип + номер» можна змінити в картці
  const card = page.getByRole('dialog').filter({ visible: true }).last()
  await expect(card.getByLabel(label(t('tasks.title')))).toHaveValue(/ \d+$/)
  await card.getByLabel(label(t('tasks.title'))).fill(title)
  await card.getByRole('button', { name: t('common.save'), exact: true }).click()
  await expectMessage(page, t('common.saved'))
  // Закрити хрестиком і дочекатися, поки шухляд не лишиться (Escape може піти в поле з фокусом)
  const open = page.getByRole('dialog').filter({ visible: true })
  await expect(async () => {
    if ((await open.count()) > 0) await open.last().locator('.ant-drawer-close').dispatchEvent('click')
    await expect(open).toHaveCount(0, { timeout: 1_000 })
  }).toPass({ timeout: 10_000 })
  const bar = grid.getByText(title)
  await expect(bar).toBeVisible()

  // Смуга → картка задачі; задача не потрібна далі — скасувати (закриття проєкту в розділі 10)
  await bar.click()
  await expect(dialog(page).getByLabel(label(t('tasks.title')))).toHaveValue(title)
  const tasks = (await (await page.request.get(`/api/v1/projects/${/\/projects\/([0-9a-f-]{36})/.exec(page.url())![1]}/tasks`)).json()) as {
    id: string
    title: string
    plannedStart?: string
    version: number
  }[]
  const created = tasks.find((x) => x.title === title)!
  expect(created.plannedStart).toBe(iso(date))
  const cancel = await page.request.post(`/api/v1/tasks/${created.id}/status`, {
    data: { status: 'cancelled', comment: 'e2e 6.26', version: created.version },
  })
  expect(cancel.ok(), await cancel.text()).toBeTruthy()
  await page.context().close()
})

test('6.24 код виду «кількість, м²»: довідник, рядок рапорту, обсяг послуги в гектарах', async ({ browser }) => {
  const s = state()
  // Довідник: новий код з видом обсягу «Кількість» в м²
  const admin = await as(browser, 'admin')
  await admin.goto('/projects')
  await admin.getByRole('button', { name: button(t('reportCatalogs.button')) }).click()
  const catalogs = dialog(admin)
  await catalogs.getByRole('button', { name: button(t('reportCatalogs.newCode')) }).click()
  await catalogs.getByLabel(label(t('projects.code'))).fill('CLR')
  await catalogs.getByLabel(label(t('projects.name'))).fill('Очищення ділянки')
  await choose(admin, catalogs.getByLabel(label(t('reportCatalogs.volumeKind'))), t('reportCatalogs.volumeKinds.quantity'))
  await choose(admin, catalogs.getByLabel(label(t('reportCatalogs.volumeUnit'))), t('volume.units.m2'))
  await catalogs.getByRole('button', { name: t('common.save') }).click()
  await expectMessage(admin, t('common.saved'))
  await expect(row(catalogs, 'Очищення ділянки')).toContainText(`${t('reportCatalogs.volumeKinds.quantity')}, ${t('volume.units.m2')}`)

  // Дані через API: код у проєкт, тип послуги в гектарах з договором 2 га, послуга, зміна сьогодні
  const request = admin.request
  const projects = (await (await request.get('/api/v1/projects')).json()) as { id: string; code: string }[]
  const projectId = projects.find((p) => p.code === s.projectCode)!.id
  const codes = (await (await request.get('/api/v1/activity-codes')).json()) as { id: string; code: string }[]
  const clr = codes.find((c) => c.code === 'CLR')!.id
  expect((await request.post(`/api/v1/projects/${projectId}/activity-codes`, { data: { codeIds: [clr] } })).ok()).toBeTruthy()
  const type = await request.post('/api/v1/service-types', {
    data: { code: 'area_clearing', name: { uk: 'Очищення ділянки' }, fields: [], unit: 'ha', contractQuantity: 2 },
  })
  expect(type.status(), await type.text()).toBe(201)
  const service = await request.post(`/api/v1/projects/${projectId}/services`, {
    data: { typeId: (await type.json()).id, code: `AREA-${s.run}`, attributes: {} },
  })
  expect(service.status(), await service.text()).toBe(201)
  const serviceId = (await service.json()).id
  const typeId = (await type.json()).id
  // Зміна поточного місяця: не впливає на місячний звіт і зведення минулого місяця (розділи 8–9)
  const today = new Date()
  const assets = (await (await request.get(`/api/v1/assets?q=${encodeURIComponent(s.rig)}`)).json()) as {
    items: { id: string; code: string }[]
  }
  const rigId = assets.items.find((a) => a.code === s.rig)!.id
  const board = await (await request.get(`/api/v1/projects/${projectId}/shift-board?from=${iso(today)}&to=${iso(today)}`)).json()
  if (!(board.shifts as { shiftCode: string; assetCode: string }[]).some((x) => x.shiftCode === 'day' && x.assetCode === s.rig)) {
    const created = await request.post(`/api/v1/projects/${projectId}/shifts`, {
      data: { assetId: rigId, date: iso(today), shiftCode: 'day' },
    })
    expect(created.status(), await created.text()).toBe(201)
  }

  // Тип послуги — в архів навіть після падіння: далі в проєктах лише типи шаблону (кнопка «Нова послуга: …» у розділі 10)
  try {
    await checkClearingReport(browser, today, projectId, serviceId)
  } finally {
    expect((await request.post(`/api/v1/service-types/${typeId}/archive`)).ok()).toBeTruthy()
    await admin.context().close()
  }
})

test('6.29 типи задач: архівні — лише за перемикачем; архів типу послуги архівує його головну задачу', async ({ browser }) => {
  // Тип послуги «Очищення ділянки» з 6.24 уже в архіві — з ним і «Виконати очищення ділянки»
  const admin = await as(browser, 'admin')
  await admin.goto('/projects')
  await admin.getByRole('button', { name: button(t('taskTypes.title')) }).click()
  const drawer = dialog(admin)
  const performType = 'Виконати очищення ділянки'
  await expect(drawer.getByText('Змінний рапорт').first()).toBeVisible()
  await expect(drawer.getByText(performType)).toHaveCount(0)
  await drawer.getByTestId('task-types-archived').click()
  await expect(drawer.getByText(performType)).toBeVisible()
  await expect(drawer.getByText('Змінний рапорт')).toHaveCount(0)
  // «Типи послуг» — так само: «Очищення ділянки» лише в архіві
  await admin.goto('/assets')
  await admin.getByRole('button', { name: t('assetTypes.title') }).click()
  await dialog(admin).getByRole('button', { name: button(t('serviceTypes.title')) }).click()
  const serviceTypes = dialog(admin)
  await expect(serviceTypes.getByText('Буріння свердловини', { exact: true })).toBeVisible()
  await expect(serviceTypes.getByText(/^Очищення ділянки/)).toHaveCount(0)
  await serviceTypes.getByTestId('service-types-archived').click()
  // В архіві поруч з назвою — мітка «В архіві»
  await expect(serviceTypes.getByText(/^Очищення ділянки/)).toBeVisible()
  await expect(serviceTypes.getByText('Буріння свердловини', { exact: true })).toHaveCount(0)
  await admin.context().close()
})

test('6.32 задача → «Додати зв’язок» → «+ Нова задача»: нова задача одразу пов’язана', async ({ browser }) => {
  const s = state()
  const page = await as(browser, 'manager')
  await openProject(page, s.projectCode)
  await tab(page, t('projects.tabs.services'))
  await page.getByRole('tabpanel').filter({ visible: true }).locator('.ant-table-row').filter({ hasText: s.hole2 }).locator('a').first().click()
  const serviceTasks = dialog(page).getByTestId('service-tasks')
  await serviceTasks.locator('.ant-table-row').first().getByText(s.hole2).first().click()
  const task = dialog(page)
  await task.getByRole('button', { name: button(t('tasks.addLink')) }).click()
  const linkModal = dialog(page)
  await choose(page, linkModal.getByLabel(label(t('tasks.linkKind'))), t('tasks.linkKinds.relates'))
  await linkModal.getByTestId('link-new-task').click()
  await page.getByRole('menuitem', { name: 'Задача', exact: true }).click()
  const created = dialog(page)
  await expect(created.getByLabel(label(t('tasks.title')))).toHaveCount(0)
  await created.getByRole('button', { name: t('common.save'), exact: true }).click()
  await expectMessage(page, t('common.saved'))
  // Нова картка закривається, у задачі свердловини — зв'язок «Пов'язана» з новою задачею
  // Назва нової задачі — «тип + номер»
  await expect(dialog(page)).toContainText(/Задача \d+/)
  await expect(dialog(page)).toContainText(t('tasks.linkGroups.related'))
  await page.context().close()
})

/** Рапорт: рядок з кодом CLR — послуга підставляється, кількість у м², підсумок і прогрес — у гектарах. */
async function checkClearingReport(browser: Browser, today: Date, projectId: string, serviceId: string) {
  const s = state()
  const page = await as(browser, 'manager')
  await openBoard(page, today)
  await shiftCell(page, today).click()
  // Шухляда зміни: кнопка «Змінний рапорт» відкриває рапорт
  await dialog(page).getByRole('button', { name: t('reports.open') }).click()
  const report = dialog(page)
  const line = timeRow(report, 0)
  // Зміна 07:00–19:00: один рядок на всю зміну
  await fillTimeRow(page, line, { to: '19:00', code: 'CLR' })
  await expect(rowTask(line)).toContainText(`AREA-${s.run}`)
  await line.getByPlaceholder(t('volume.quantity')).fill('17000')
  await report.getByRole('button', { name: t('reports.saveDraft') }).click()
  await expectMessage(page, t('common.saved'))
  await expect(report.getByTestId('volume-totals')).toContainText(`1,7 ${t('volume.units.ha')}`)

  // Прогрес послуги: 1,7 з 2 га — 85 %
  const progress = await (await page.request.get(`/api/v1/services/${serviceId}/progress`)).json()
  expect(progress.unit).toBe('ha')
  expect(Number(progress.done)).toBe(1.7)
  expect(Number(progress.percent)).toBe(85)
  // Зведений звіт (з чернетками): обсяг послуги в гектарах
  const summary = await (
    await page.request.get(`/api/v1/reports/summary?projectId=${projectId}&from=${iso(today)}&to=${iso(today)}&period=month&depthStep=100&includeDrafts=true`)
  ).json()
  const volume = (summary.total.volumes as { serviceCode: string; unit: string; quantity: number }[]).find(
    (v) => v.serviceCode === `AREA-${s.run}`,
  )!
  expect(volume.unit).toBe('ha')
  expect(Number(volume.quantity)).toBe(1.7)
  await page.context().close()
}

// ---------------------------------------------------------------- API-допоміжні (дані, не перевірки інтерфейсу)

interface BoardShift {
  id: string
  date: string
  shiftCode: string
  assetCode: string
}

async function findShift(request: APIRequestContext, date: Date): Promise<string> {
  const projects = (await (await request.get('/api/v1/projects')).json()) as { id: string; code: string }[]
  const project = projects.find((p) => p.code === state().projectCode)!
  const board = await (
    await request.get(`/api/v1/projects/${project.id}/shift-board?from=${iso(date)}&to=${iso(date)}`)
  ).json()
  const shift = (board.shifts as BoardShift[]).find((x) => x.shiftCode === 'day' && x.assetCode === state().rig)
  expect(shift, `зміна ${iso(date)}`).toBeTruthy()
  return shift!.id
}

/** Чек-лист зміни: усі пункти «Так». */
export async function passChecklist(request: APIRequestContext, date: Date) {
  const shiftId = await findShift(request, date)
  const checklist = await (await request.get(`/api/v1/shifts/${shiftId}/checklist`)).json()
  const response = await request.post(`/api/v1/shifts/${shiftId}/checklist`, {
    data: { answers: (checklist.items as { key: string }[]).map((i) => ({ key: i.key, result: 'pass' })) },
  })
  expect(response.ok(), await response.text()).toBeTruthy()
}

/** Рапорт на всю зміну: буріння по першій свердловині на `meters` м від останнього «до», подати. */
async function submitReportViaApi(request: APIRequestContext, date: Date, meters: number) {
  await passChecklist(request, date)
  const shiftId = await findShift(request, date)
  const report = await (await request.get(`/api/v1/shifts/${shiftId}/report`)).json()
  const codes = (await (await request.get('/api/v1/activity-codes')).json()) as { id: string; code: string }[]
  const drl = codes.find((c) => c.code === 'DRL')!.id
  const start = (report.prefill as { taskId?: string; depthFrom: number }[]).find((p) => p.taskId)!
  const body = {
    version: report.version,
    times: [
      {
        startMinute: 0,
        endMinute: report.durationMinutes,
        activityCodeId: drl,
        taskId: start.taskId,
        interval: { depthFrom: start.depthFrom, depthTo: start.depthFrom + meters, coreSize: 'HQ', coreLength: meters - 0.5 },
      },
    ],
    quantities: [],
    consumables: [],
    meters: [],
  }
  const saved = await request.put(`/api/v1/shifts/${shiftId}/report`, { data: body })
  expect(saved.ok(), await saved.text()).toBeTruthy()
  const version = (await saved.json()).version
  const submitted = await request.post(`/api/v1/shifts/${shiftId}/report/submit`, { data: { version } })
  expect(submitted.ok(), await submitted.text()).toBeTruthy()
}

/** Погоджувач задачі рапорту зміни — за ім'ям з можливих погоджувачів проєкту. */
async function setReportApprover(request: APIRequestContext, date: Date, name: string) {
  const shiftId = await findShift(request, date)
  const shift = await (await request.get(`/api/v1/shifts/${shiftId}`)).json()
  const reportTask = (shift.tasks as { id: string; typeCode: string }[]).find((x) => x.typeCode === 'shift_report')!
  const task = await (await request.get(`/api/v1/tasks/${reportTask.id}`)).json()
  const options = (await (await request.get(`/api/v1/projects/${task.projectId}/approver-options`)).json()) as {
    userId: string
    fullName: string
  }[]
  const approver = options.find((o) => o.fullName === name)!
  const response = await request.put(`/api/v1/tasks/${task.id}`, {
    data: {
      title: task.title,
      description: task.description,
      assigneeId: task.assigneeId,
      serviceId: task.serviceId,
      assetId: task.assetId,
      attributes: task.attributes,
      plannedStart: task.plannedStart,
      plannedEnd: task.plannedEnd,
      requiresApproval: true,
      approverId: approver.userId,
      version: task.version,
    },
  })
  expect(response.ok(), await response.text()).toBeTruthy()
}
