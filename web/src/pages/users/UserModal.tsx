import { DeleteOutlined, KeyOutlined } from '@ant-design/icons'
import {
  App,
  Button,
  DatePicker,
  Descriptions,
  Flex,
  Form,
  Input,
  Modal,
  Popconfirm,
  Select,
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
} from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router'
import { useSession } from '../../api/auth'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { EMPLOYMENT_TYPES, usePersonnelHistory, usePositions } from '../../api/personnel'
import { formatPeriod, useAssignPersonnel, useProjects } from '../../api/projects'
import { PORTAL_BASES, useRoleLabel, useRoleNames } from '../../api/roles'
import {
  type UserProject,
  useChangeRole,
  useMemberAccess,
  useSaveMemberAccess,
  useSaveUser,
  useSetLogin,
  useSetUserEnabled,
  useUser,
  useUserProjectAction,
  useUserProjects,
} from '../../api/users'
import { localized } from '../../i18n/localized'

/**
 * Картка людини: «Головна» (ім'я, профіль — посада, зайнятість, організація, примітки; вхід — телефон і пароль,
 * якщо їх ще немає; статус), «Призначення» (на проєкти з датами й посадою), «Проєкти» («Усі проєкти» або
 * список з доступом), «Ролі» (основна й додаткові). Себе не змінюють.
 */
export function UserModal({ userId, onClose }: { userId?: string; onClose: () => void }) {
  const { t } = useTranslation()
  const user = useUser(userId)
  const u = user.data
  return (
    <Modal open={!!userId} title={u?.fullName ?? ''} footer={null} width={760} onCancel={onClose} destroyOnHidden>
      {u && (
        <Tabs
          items={[
            { key: 'main', label: t('users.tabMain'), children: <MainTab userId={u.userId} /> },
            ...(u.personnelId
              ? [{ key: 'assignments', label: t('personnel.assignments'), children: <AssignmentsTab personnelId={u.personnelId} /> }]
              : []),
            { key: 'projects', label: t('users.tabProjects'), children: <ProjectsTab userId={u.userId} /> },
            { key: 'roles', label: t('users.tabRoles'), children: <RolesTab userId={u.userId} /> },
          ]}
        />
      )}
    </Modal>
  )
}

function useIsSelf(userId: string) {
  const { data: session } = useSession()
  return session?.user.id === userId
}

interface ProfileValues {
  fullName: string
  positionId?: string
  employmentType?: string
  organization?: string
  notes?: string
}

function MainTab({ userId }: { userId: string }) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const u = useUser(userId).data!
  const self = useIsSelf(userId)
  const saveUser = useSaveUser()
  const setEnabled = useSetUserEnabled()
  const positions = usePositions()
  const [form] = Form.useForm<ProfileValues>()
  const [loginOpen, setLoginOpen] = useState(false)
  const onError = (e: Error) => message.error(errorMessage(e, t))

  return (
    <Flex vertical gap={16}>
      <Form<ProfileValues>
        form={form}
        name="user-profile"
        layout="vertical"
        initialValues={{
          fullName: u.fullName,
          positionId: u.positionId,
          employmentType: u.employmentType ?? 'staff',
          organization: u.organization,
          notes: u.notes,
        }}
        onFinish={(v) =>
          saveUser.mutate(
            { userId, body: v },
            {
              onSuccess: () => message.success(t('common.saved')),
              onError: (error) => {
                if (!applyFieldErrors(form, error, t)) onError(error)
              },
            },
          )
        }
      >
        <Form.Item name="fullName" label={t('customers.fullName')} rules={[{ required: true, message: t('validation.required') }]}>
          <Input maxLength={200} />
        </Form.Item>
        {!u.portal && (
          <>
            <Form.Item name="positionId" label={t('personnel.position')}>
              <Select
                allowClear
                showSearch={{ optionFilterProp: 'label' }}
                options={(positions.data ?? []).map((p) => ({ value: p.id, label: localized(p.name, i18n.language) }))}
              />
            </Form.Item>
            <Flex gap={12}>
              <Form.Item name="employmentType" label={t('personnel.employmentType')} style={{ flex: 1 }}>
                <Select options={EMPLOYMENT_TYPES.map((v) => ({ value: v, label: t(`personnel.employment.${v}`) }))} />
              </Form.Item>
              <Form.Item name="organization" label={t('personnel.organization')} style={{ flex: 1 }}>
                <Input />
              </Form.Item>
            </Flex>
            <Form.Item name="notes" label={t('customers.notes')}>
              <Input.TextArea rows={2} />
            </Form.Item>
          </>
        )}
        <Button htmlType="submit" loading={saveUser.isPending}>
          {t('common.save')}
        </Button>
      </Form>
      <Descriptions column={1} size="small" bordered>
        <Descriptions.Item label={t('users.login')}>
          <Flex gap={8} align="center" wrap>
            {u.phone ?? '—'}
            {u.login !== 'ok' && <Tag>{t(`users.loginStates.${u.login}`)}</Tag>}
            {!self && !u.portal && (u.login === 'no_phone' || u.login === 'no_password') && (
              <Button size="small" icon={<KeyOutlined />} onClick={() => setLoginOpen(true)} data-testid="user-open-login">
                {u.login === 'no_phone' ? t('users.addPhone') : t('users.setPassword')}
              </Button>
            )}
          </Flex>
        </Descriptions.Item>
        <Descriptions.Item label={t('users.status')}>
          <Flex gap={8} align="center">
            <Tag color={u.status === 'disabled' ? 'red' : 'green'}>{u.status === 'disabled' ? t('users.disabled') : t('users.active')}</Tag>
            {!self && !u.portal && (
              <Popconfirm
                title={u.status === 'disabled' ? t('users.enableConfirm') : t('users.disableConfirm')}
                onConfirm={() => setEnabled.mutate({ userId, enabled: u.status === 'disabled' }, { onError })}
              >
                <Button size="small" danger={u.status !== 'disabled'}>
                  {u.status === 'disabled' ? t('users.enable') : t('users.disable')}
                </Button>
              </Popconfirm>
            )}
            {u.portal && <Typography.Text type="secondary">{t('users.portalHint')}</Typography.Text>}
          </Flex>
        </Descriptions.Item>
        <Descriptions.Item label={t('users.kind')}>{t(`rolesAdmin.kinds.${u.kind}`)}</Descriptions.Item>
        {u.customerName && <Descriptions.Item label={t('users.customer')}>{u.customerName}</Descriptions.Item>}
        <Descriptions.Item label={t('users.added')}>{dayjs(u.createdAt).format('DD.MM.YYYY')}</Descriptions.Item>
      </Descriptions>
      <LoginModal open={loginOpen} userId={userId} onClose={() => setLoginOpen(false)} />
    </Flex>
  )
}

function LoginModal({ open, userId, onClose }: { open: boolean; userId: string; onClose: () => void }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const u = useUser(userId).data!
  const setLogin = useSetLogin()
  const [form] = Form.useForm<{ phone?: string; password?: string }>()
  return (
    <Modal
      open={open}
      title={t('users.openLogin', { name: u.fullName })}
      onCancel={onClose}
      onOk={() => form.submit()}
      okText={t('common.save')}
      cancelText={t('common.cancel')}
      confirmLoading={setLogin.isPending}
      destroyOnHidden
    >
      <Form
        form={form}
        name="user-login"
        layout="vertical"
        onFinish={(v) =>
          setLogin.mutate(
            { userId, phone: v.phone?.trim() || undefined, password: v.password || undefined },
            {
              onSuccess: () => {
                message.success(t('common.saved'))
                onClose()
              },
              onError: (error) => {
                if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
              },
            },
          )
        }
      >
        {!u.phone && (
          <Form.Item name="phone" label={t('customers.phone')} extra={t('personnel.phoneHint')} rules={[{ required: true, message: t('validation.required') }]}>
            <Input />
          </Form.Item>
        )}
        <Form.Item name="password" label={t('customers.initialPassword')} extra={t('users.passwordHint')}>
          <Input.Password autoComplete="new-password" />
        </Form.Item>
      </Form>
    </Modal>
  )
}

interface AssignValues {
  projectId: string
  positionId?: string
  start: Dayjs
  end?: Dayjs | null
}

function AssignmentsTab({ personnelId }: { personnelId: string }) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const history = usePersonnelHistory(personnelId)
  const projects = useProjects()
  const positions = usePositions()
  const [form] = Form.useForm<AssignValues>()
  const projectId = Form.useWatch('projectId', form)
  const assign = useAssignPersonnel(projectId ?? '')
  const projectCode = (id: string) => projects.data?.find((p) => p.id === id)?.code ?? '…'
  return (
    <Flex vertical gap={12}>
      <Table
        rowKey="id"
        size="small"
        pagination={false}
        data-testid="user-assignments"
        loading={history.isPending}
        dataSource={history.data ?? []}
        locale={{ emptyText: t('personnel.noAssignments') }}
        columns={[
          { title: t('projects.code'), key: 'project', render: (_, a) => <Link to={`/projects/${a.projectId}`}>{projectCode(a.projectId)}</Link> },
          { title: t('personnel.position'), key: 'position', render: (_, a) => localized(a.positionName, i18n.language) },
          { title: t('users.period'), key: 'period', render: (_, a) => formatPeriod(a.startDate, a.endDate) },
          { key: 'active', width: 90, render: (_, a) => a.active && <Tag color="green">{t('projects.current')}</Tag> },
        ]}
      />
      <Form<AssignValues>
        form={form}
        name="user-assign"
        layout="inline"
        initialValues={{ start: dayjs() }}
        onFinish={(v) =>
          assign.mutate(
            {
              personnelId,
              positionId: v.positionId,
              startDate: v.start.format('YYYY-MM-DD'),
              endDate: v.end ? v.end.format('YYYY-MM-DD') : undefined,
            },
            {
              onSuccess: () => {
                message.success(t('common.saved'))
                form.resetFields()
              },
              onError: (error) => {
                if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
              },
            },
          )
        }
      >
        <Form.Item name="projectId" rules={[{ required: true, message: t('validation.required') }]}>
          <Select
            style={{ width: 220 }}
            showSearch={{ optionFilterProp: 'label' }}
            placeholder={t('users.project')}
            options={(projects.data ?? []).map((p) => ({ value: p.id, label: `${p.code} · ${p.name}` }))}
          />
        </Form.Item>
        <Form.Item name="positionId">
          <Select
            allowClear
            style={{ width: 180 }}
            showSearch={{ optionFilterProp: 'label' }}
            placeholder={t('assignments.positionOnProject')}
            options={(positions.data ?? []).map((p) => ({ value: p.id, label: localized(p.name, i18n.language) }))}
          />
        </Form.Item>
        <Form.Item name="start" rules={[{ required: true, message: t('validation.required') }]}>
          <DatePicker format="DD.MM.YYYY" placeholder={t('assignments.from')} />
        </Form.Item>
        <Form.Item name="end">
          <DatePicker format="DD.MM.YYYY" placeholder={t('assignments.to')} />
        </Form.Item>
        <Form.Item>
          <Button htmlType="submit" loading={assign.isPending}>
            {t('users.assign')}
          </Button>
        </Form.Item>
      </Form>
    </Flex>
  )
}

function ProjectsTab({ userId }: { userId: string }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const self = useIsSelf(userId)
  const projects = useUserProjects(userId)
  const all = useProjects()
  const access = useMemberAccess(userId)
  const save = useSaveMemberAccess()
  const action = useUserProjectAction()
  const [adding, setAdding] = useState<string | null>(null)
  const u = useUser(userId).data!
  const onError = (e: Error) => message.error(errorMessage(e, t))
  const own = new Set((projects.data ?? []).map((p) => p.projectId))
  const options = (all.data ?? []).filter((p) => !own.has(p.id)).map((p) => ({ value: p.id, label: `${p.code} · ${p.name}` }))

  return (
    <Flex vertical gap={12}>
      <Flex gap={8} align="center">
        <Switch
          checked={!!access.data?.allProjects}
          disabled={self || !access.data}
          loading={save.isPending}
          onChange={(allProjects) =>
            save.mutate({ userId, extraRoles: access.data?.extraRoles ?? [], allProjects }, { onError })
          }
          data-testid="user-all-projects"
        />
        <Typography.Text>{t('users.allProjects')}</Typography.Text>
        <Typography.Text type="secondary">{t('users.allProjectsHint')}</Typography.Text>
      </Flex>
      {u.kind === 'portal' && u.customerName && (
        <Typography.Text type="secondary">{t('users.customerProjectsHint', { customer: u.customerName })}</Typography.Text>
      )}
      <Table<UserProject>
        rowKey="projectId"
        size="small"
        pagination={false}
        data-testid="user-projects"
        loading={projects.isPending}
        dataSource={projects.data ?? []}
        locale={{ emptyText: t('users.noProjects') }}
        columns={[
          { title: t('projects.code'), dataIndex: 'code', width: 120 },
          { title: t('projects.name'), dataIndex: 'name' },
          { title: t('users.grantedBy'), key: 'by', render: (_, p) => [p.grantedByName, dayjs(p.grantedAt).format('DD.MM.YYYY')].filter(Boolean).join(' · ') },
          {
            key: 'remove',
            width: 48,
            render: (_, p) => (
              <Popconfirm title={t('users.removeProjectConfirm')} onConfirm={() => action.mutate({ userId, projectId: p.projectId, remove: true }, { onError })}>
                <Button size="small" type="text" danger icon={<DeleteOutlined />} aria-label={t('common.delete')} />
              </Popconfirm>
            ),
          },
        ]}
      />
      <Select<string>
        showSearch={{ optionFilterProp: 'label' }}
        value={adding}
        placeholder={t('users.addProject')}
        options={options}
        loading={action.isPending}
        onChange={(projectId) => {
          setAdding(projectId)
          action.mutate({ userId, projectId }, { onSettled: () => setAdding(null), onError })
        }}
        data-testid="user-project-add"
      />
    </Flex>
  )
}

function RolesTab({ userId }: { userId: string }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const self = useIsSelf(userId)
  const u = useUser(userId).data!
  const roles = useRoleNames()
  const label = useRoleLabel()
  const access = useMemberAccess(userId)
  const save = useSaveMemberAccess()
  const changeRole = useChangeRole()
  const onError = (e: Error) => message.error(errorMessage(e, t))
  const name = (code: string) => {
    const r = (roles.data ?? []).find((x) => x.code === code)
    return r?.custom ? r.name : label(code)
  }
  const extra = access.data?.extraRoles ?? []
  const free = (roles.data ?? []).filter((r) => r.code !== u.role && !extra.includes(r.code))
  const staffOptions = (roles.data ?? [])
    .filter((r) => !PORTAL_BASES.includes(r.baseCode))
    .map((r) => ({ value: r.code, label: r.custom ? r.name : label(r.code) }))
  const setExtra = (codes: string[]) => save.mutate({ userId, extraRoles: codes, allProjects: !!access.data?.allProjects }, { onError })

  return (
    <Flex vertical gap={12}>
      {self && <Typography.Text type="secondary">{t('users.selfHint')}</Typography.Text>}
      <Flex gap={8} align="center" wrap>
        <Typography.Text strong>{t('users.mainRole')}:</Typography.Text>
        {!u.portal && !self ? (
          <Select
            style={{ minWidth: 220 }}
            value={u.role}
            options={staffOptions}
            loading={changeRole.isPending}
            onChange={(role) => changeRole.mutate({ userId, role }, { onError })}
            data-testid="user-main-role"
          />
        ) : (
          <Tag>{name(u.role)}</Tag>
        )}
        <Typography.Text type="secondary">{t('users.mainRoleHint')}</Typography.Text>
      </Flex>
      <Table<{ code: string }>
        rowKey="code"
        size="small"
        pagination={false}
        data-testid="user-roles"
        loading={access.isPending}
        dataSource={extra.map((code) => ({ code }))}
        locale={{ emptyText: t('users.noExtraRoles') }}
        columns={[
          { title: t('users.extraRoles'), key: 'name', render: (_, r) => name(r.code) },
          ...(self
            ? []
            : [
                {
                  key: 'remove',
                  width: 48,
                  render: (_: unknown, r: { code: string }) => (
                    <Button
                      size="small"
                      type="text"
                      danger
                      icon={<DeleteOutlined />}
                      aria-label={t('common.delete')}
                      onClick={() => setExtra(extra.filter((c) => c !== r.code))}
                    />
                  ),
                },
              ]),
        ]}
      />
      {!self && (
        <Select<string>
          showSearch={{ optionFilterProp: 'label' }}
          value={null as unknown as string}
          placeholder={t('users.addRole')}
          loading={save.isPending}
          options={free.map((r) => ({ value: r.code, label: name(r.code) }))}
          onChange={(code) => setExtra([...extra, code])}
          data-testid="user-role-add"
        />
      )}
    </Flex>
  )
}
