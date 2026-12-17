import { App, Button, Descriptions, Divider, Flex, Form, Select, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useEffect } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { ApiError } from '../../api/client'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { type Project, useMembers, useSaveResponsibles, useUpdateProject } from '../../api/projects'
import { ProjectFields } from './ProjectFields'

interface FormValues {
  code: string
  name: string
  customerId?: string
  managerId?: string
  location?: string
  country?: string
  timeZone: string
  startDate: Dayjs
  endDate?: Dayjs
}

/** Загальні дані проєкту: форма для project.manage, інакше — лише перегляд. */
export function ProjectGeneralTab({ project }: { project: Project }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const { data: session } = useSession()
  const [form] = Form.useForm<FormValues>()
  const update = useUpdateProject()
  const canManage = hasPermission(session, 'project.manage')

  useEffect(() => {
    form.setFieldsValue({
      code: project.code,
      name: project.name,
      customerId: project.customerId,
      managerId: project.managerId ?? undefined,
      location: project.location,
      country: project.country,
      timeZone: project.timeZone,
      startDate: dayjs(project.startDate),
      endDate: project.endDate ? dayjs(project.endDate) : undefined,
    })
  }, [project, form])

  if (!canManage) {
    return (
      <Descriptions
        column={1}
        bordered
        size="small"
        style={{ maxWidth: 640 }}
        items={[
          { label: t('projects.customer'), children: project.customerName ?? '—' },
          { label: t('projects.manager'), children: project.managerName ?? '—' },
          { label: t('projects.supervisors'), children: names(project.supervisors) },
          { label: t('projects.storekeepers'), children: names(project.storekeepers) },
          { label: t('projects.location'), children: [project.location, project.country].filter(Boolean).join(', ') },
          { label: t('projects.timeZone'), children: project.timeZone },
          { label: t('projects.startDate'), children: dayjs(project.startDate).format('DD.MM.YYYY') },
          { label: t('projects.endDate'), children: project.endDate ? dayjs(project.endDate).format('DD.MM.YYYY') : '—' },
        ]}
      />
    )
  }

  const onFinish = (values: FormValues) => {
    update.mutate(
      {
        id: project.id,
        body: {
          ...values,
          customerId: values.customerId ?? undefined,
          country: values.country?.toUpperCase() || undefined,
          startDate: values.startDate.format('YYYY-MM-DD'),
          endDate: values.endDate?.format('YYYY-MM-DD'),
          version: project.version,
        },
      },
      {
        onSuccess: () => message.success(t('common.saved')),
        onError: (error) => {
          if (error instanceof ApiError && error.code === 'stale_version') {
            message.error(t('apiErrors.stale_version'))
          } else if (!applyFieldErrors(form, error, t)) {
            message.error(errorMessage(error, t))
          }
        },
      },
    )
  }

  return (
    <Flex vertical style={{ maxWidth: 560 }}>
      <Form<FormValues> form={form} layout="vertical" onFinish={onFinish} requiredMark="optional">
        <ProjectFields />
        <Button type="primary" htmlType="submit" loading={update.isPending}>
          {t('common.save')}
        </Button>
      </Form>
      <ResponsiblesForm project={project} />
    </Flex>
  )
}

function names(list: Project['supervisors']) {
  return list.length ? list.map((r) => r.fullName).join(', ') : '—'
}

interface ResponsiblesValues {
  supervisors: string[]
  storekeepers: string[]
}

/**
 * Відповідальні проєкту (крок Г2): супервайзери й комірники — будь-хто з входом, крім представників замовника.
 * Задачі без виконавця йдуть тому зі списку, хто сьогодні на проєкті, інакше першому.
 */
function ResponsiblesForm({ project }: { project: Project }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<ResponsiblesValues>()
  const members = useMembers(true)
  const save = useSaveResponsibles()
  const current = [...project.supervisors, ...project.storekeepers]
  const options = [
    ...(members.data ?? [])
      .filter((m) => !m.portal && m.status === 'active' && m.canLogin)
      .map((m) => ({ value: m.userId, label: m.fullName })),
    // Уже вибрані, навіть якщо вхід відтоді закрили — щоб їх можна було прибрати
    ...current
      .filter((r) => !(members.data ?? []).some((m) => m.userId === r.userId && !m.portal && m.status === 'active' && m.canLogin))
      .map((r) => ({ value: r.userId, label: r.fullName })),
  ].filter((o, i, all) => all.findIndex((x) => x.value === o.value) === i)

  useEffect(() => {
    form.setFieldsValue({
      supervisors: project.supervisors.map((r) => r.userId),
      storekeepers: project.storekeepers.map((r) => r.userId),
    })
  }, [project, form])

  return (
    <>
      <Divider titlePlacement="start">{t('projects.responsibles')}</Divider>
      <Typography.Paragraph type="secondary">{t('projects.responsiblesHint')}</Typography.Paragraph>
      <Form<ResponsiblesValues>
        form={form}
        name="project-responsibles"
        layout="vertical"
        onFinish={(values) =>
          save.mutate(
            { id: project.id, body: { supervisors: values.supervisors ?? [], storekeepers: values.storekeepers ?? [] } },
            {
              onSuccess: () => message.success(t('common.saved')),
              onError: (error) => {
                if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
              },
            },
          )
        }
      >
        <Form.Item name="supervisors" label={t('projects.supervisors')}>
          <Select
            mode="multiple"
            showSearch={{ optionFilterProp: 'label' }}
            loading={members.isPending}
            options={options}
            data-testid="project-supervisors"
          />
        </Form.Item>
        <Form.Item name="storekeepers" label={t('projects.storekeepers')}>
          <Select
            mode="multiple"
            showSearch={{ optionFilterProp: 'label' }}
            loading={members.isPending}
            options={options}
            data-testid="project-storekeepers"
          />
        </Form.Item>
        <Button htmlType="submit" loading={save.isPending} data-testid="project-responsibles-save">
          {t('common.save')}
        </Button>
      </Form>
    </>
  )
}
