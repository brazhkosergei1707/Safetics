import { PlusOutlined } from '@ant-design/icons'
import { App, Button, Flex, Form, Input, Modal, Select, Table, Tabs, Tag, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useSearchParams } from 'react-router'
import { hasPermission, useSession } from '../../api/auth'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { EMPLOYMENT_TYPES, usePositions } from '../../api/personnel'
import { PORTAL_BASES, useRoleLabel, useRoleNames } from '../../api/roles'
import { useCustomers } from '../../api/customers'
import { type CompanyUser, useAddUser, useUsers } from '../../api/users'
import { localized } from '../../i18n/localized'
import { ExcelImportButtons } from '../../components/ExcelImportButtons'
import { PositionsTab } from '../personnel/PositionsTab'
import { RolesTab } from './RolesTab'
import { UserModal } from './UserModal'

interface AddValues {
  fullName: string
  phone?: string
  role: string
  password?: string
  positionId?: string
  employmentType: string
  organization?: string
  notes?: string
  customerId?: string
}

const LOGIN_COLORS: Record<CompanyUser['login'], string> = {
  ok: 'green',
  no_phone: 'default',
  no_password: 'orange',
  disabled: 'red',
}

/**
 * Користувачі: усі люди компанії (офіс, виконавці, представники замовника) — кожна людина є користувачем;
 * без телефону чи пароля людина є в бригадах і табелі, але не входить. Вкладки «Ролі» (ролі й дозволи,
 * staff.manage) і «Посади» — довідник посад. Вкладка — у параметрі ?tab= (старий /roles веде на «Ролі»).
 */
export function UsersPage() {
  const { t } = useTranslation()
  const { data: session } = useSession()
  const canPeople = hasPermission(session, 'staff.manage') || hasPermission(session, 'personnel.manage')
  const canRoles = hasPermission(session, 'staff.manage')
  const [params, setParams] = useSearchParams()
  const items = [
    ...(canPeople ? [{ key: 'people', label: t('personnel.tabs.people'), children: <PeopleTab /> }] : []),
    ...(canRoles ? [{ key: 'roles', label: t('nav.roles'), children: <RolesTab /> }] : []),
    { key: 'positions', label: t('personnel.tabs.positions'), children: <PositionsTab /> },
  ]
  const requested = params.get('tab')
  const active = items.some((i) => i.key === requested) ? requested! : items[0].key
  return (
    <>
      <Typography.Title level={2} style={{ marginTop: 0 }}>
        {t('nav.users')}
      </Typography.Title>
      <Tabs
        activeKey={active}
        onChange={(key) => setParams(key === items[0].key ? {} : { tab: key }, { replace: true })}
        items={items}
      />
    </>
  )
}

function PeopleTab() {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const { data: session } = useSession()
  const users = useUsers()
  const add = useAddUser()
  const positions = usePositions()
  const [form] = Form.useForm<AddValues>()
  const [open, setOpen] = useState(false)

  const roleNames = useRoleNames()
  const label = useRoleLabel()
  // Від найменших прав до найбільших, далі власні ролі
  const order = (code: string) => {
    const i = ['worker', 'manager', 'head_manager', 'director', 'admin'].indexOf(code)
    return i < 0 ? 99 : i
  }
  // Крок В: ролі замовника — теж тут, з обов'язковим «Замовник»
  const roleOptions = (roleNames.data ?? [])
    .sort((a, b) => order(a.code) - order(b.code))
    .map((r) => ({ value: r.code, label: r.custom ? r.name : label(r.code) }))
  const chosenRole = Form.useWatch('role', form)
  const portalRole = (roleNames.data ?? []).some((r) => r.code === chosenRole && PORTAL_BASES.includes(r.baseCode))
  const customers = useCustomers({}, portalRole)
  const positionOptions = (positions.data ?? []).map((p) => ({ value: p.id, label: localized(p.name, i18n.language) }))
  const positionName = (id?: string | null) => localized(positions.data?.find((p) => p.id === id)?.name, i18n.language)

  const onFinish = (values: AddValues) => {
    add.mutate(
      { ...values, phone: values.phone?.trim() || undefined, password: values.password || undefined },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          setOpen(false)
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )
  }

  const [query, setQuery] = useState('')
  const [roleFilter, setRoleFilter] = useState<string>()
  const [statusFilter, setStatusFilter] = useState<string>()
  const [positionFilter, setPositionFilter] = useState<string>()
  const [openUser, setOpenUser] = useState<string>()
  const allRoleOptions = (roleNames.data ?? []).map((r) => ({ value: r.code, label: r.custom ? r.name : label(r.code) }))
  const q = query.trim().toLowerCase()
  const rows = (users.data ?? []).filter(
    (u) =>
      (!q ||
        u.fullName.toLowerCase().includes(q) ||
        (u.phone ?? '').includes(q) ||
        (u.organization ?? '').toLowerCase().includes(q)) &&
      (!roleFilter || u.role === roleFilter || u.extraRoles.includes(roleFilter)) &&
      (!statusFilter || u.status === statusFilter) &&
      (!positionFilter || u.positionId === positionFilter),
  )

  return (
    <>
      <Flex justify="space-between" align="center" style={{ marginBottom: 8 }} wrap gap={8}>
        <Flex gap={8} wrap>
          <Input.Search
            allowClear
            style={{ width: 240 }}
            placeholder={t('users.search')}
            onChange={(e) => setQuery(e.target.value)}
            data-testid="users-search"
          />
          <Select allowClear style={{ width: 200 }} placeholder={t('users.allRoles')} value={roleFilter} onChange={setRoleFilter} options={allRoleOptions} />
          <Select
            allowClear
            showSearch={{ optionFilterProp: 'label' }}
            style={{ width: 200 }}
            placeholder={t('users.allPositions')}
            value={positionFilter}
            onChange={setPositionFilter}
            options={positionOptions}
          />
          <Select
            allowClear
            style={{ width: 160 }}
            placeholder={t('users.allStatuses')}
            value={statusFilter}
            onChange={setStatusFilter}
            options={[
              { value: 'active', label: t('users.active') },
              { value: 'disabled', label: t('users.disabled') },
            ]}
          />
        </Flex>
        <Flex gap={8} wrap>
          <ExcelImportButtons
            path="/api/v1/users/import"
            fileName="safetics-users.xlsx"
            testId="users-excel"
            invalidate={[['users'], ['members'], ['personnel'], ['projects']]}
            columns={{
              id: 'ID',
              fullName: t('users.fullName'),
              phone: t('auth.phone'),
              password: t('auth.password'),
              role: t('users.role'),
              extraRoles: t('users.extraRoles'),
              position: t('personnel.position'),
              employmentType: t('personnel.employmentType'),
              organization: t('personnel.organization'),
              notes: t('personnel.notes'),
              status: t('users.status'),
              allProjects: t('users.allProjects'),
              projects: t('nav.projects'),
            }}
          />
          <Button
            type="primary"
            icon={<PlusOutlined />}
            onClick={() => {
              form.resetFields()
              form.setFieldsValue({ role: 'worker', employmentType: 'staff' })
              setOpen(true)
            }}
          >
            {t('personnel.add')}
          </Button>
        </Flex>
      </Flex>

      <Table<CompanyUser>
        rowKey="userId"
        size="middle"
        data-testid="users-table"
        loading={users.isPending}
        dataSource={rows}
        pagination={{ pageSize: 50, hideOnSinglePage: true }}
        onRow={(u) => ({ onClick: () => setOpenUser(u.userId), style: { cursor: 'pointer' } })}
        columns={[
          {
            title: t('customers.fullName'),
            dataIndex: 'fullName',
            render: (name: string, u) => (
              <Flex gap={8} align="center" wrap>
                <Typography.Link>{name}</Typography.Link>
                {u.userId === session?.user.id && <Tag>{t('users.you')}</Tag>}
              </Flex>
            ),
          },
          { title: t('customers.phone'), dataIndex: 'phone', render: (phone?: string) => phone ?? '—' },
          {
            title: t('personnel.position'),
            key: 'position',
            render: (_, u) =>
              [positionName(u.positionId), u.organization].filter(Boolean).join(' · ') ||
              (u.customerName ? u.customerName : '—'),
          },
          {
            title: t('users.roles'),
            key: 'roles',
            render: (_, u) => (
              <Flex gap={4} wrap>
                <Tag color={u.kind === 'portal' ? 'purple' : u.kind === 'worker' ? 'cyan' : 'blue'}>{label(u.role)}</Tag>
                {u.extraRoles.map((code) => (
                  <Tag key={code}>{label(code)}</Tag>
                ))}
              </Flex>
            ),
          },
          {
            title: t('users.status'),
            key: 'login',
            render: (_, u) => <Tag color={LOGIN_COLORS[u.login]}>{t(`users.loginStates.${u.login}`)}</Tag>,
          },
          {
            title: t('users.projects'),
            key: 'projects',
            render: (_, u) =>
              u.allProjects ? (
                <Tag color="gold">{t('users.allProjects')}</Tag>
              ) : (
                u.projects || '—'
              ),
          },
        ]}
      />
      <UserModal userId={openUser} onClose={() => setOpenUser(undefined)} />
      <Modal
        open={open}
        title={t('personnel.add')}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        okText={t('common.save')}
        cancelText={t('common.cancel')}
        confirmLoading={add.isPending}
      >
        <Form<AddValues> form={form} name="add-person" layout="vertical" onFinish={onFinish} requiredMark="optional">
          <Form.Item name="fullName" label={t('customers.fullName')} rules={[{ required: true, message: t('validation.required') }]}>
            <Input maxLength={200} />
          </Form.Item>
          <Form.Item name="phone" label={t('customers.phone')} extra={t('personnel.phoneHint')}>
            <Input />
          </Form.Item>
          <Form.Item name="role" label={t('session.role')} rules={[{ required: true }]} extra={t('users.roleHint')}>
            <Select options={roleOptions} data-testid="add-person-role" />
          </Form.Item>
          {portalRole ? (
            <Form.Item
              name="customerId"
              label={t('users.customer')}
              extra={t('users.customerHint')}
              rules={[{ required: true, message: t('validation.required') }]}
            >
              <Select
                showSearch={{ optionFilterProp: 'label' }}
                loading={customers.isPending}
                options={(customers.data ?? []).map((c) => ({ value: c.id, label: c.name }))}
                data-testid="add-person-customer"
              />
            </Form.Item>
          ) : (
            <>
              <Form.Item name="positionId" label={t('personnel.position')}>
                <Select allowClear showSearch={{ optionFilterProp: 'label' }} options={positionOptions} />
              </Form.Item>
              <Flex gap={12}>
                <Form.Item name="employmentType" label={t('personnel.employmentType')} style={{ flex: 1 }}>
                  <Select options={EMPLOYMENT_TYPES.map((v) => ({ value: v, label: t(`personnel.employment.${v}`) }))} />
                </Form.Item>
                <Form.Item name="organization" label={t('personnel.organization')} style={{ flex: 1 }}>
                  <Input />
                </Form.Item>
              </Flex>
            </>
          )}
          <Form.Item name="password" label={t('customers.initialPassword')} extra={t('users.passwordHint')}>
            <Input.Password autoComplete="new-password" />
          </Form.Item>
        </Form>
      </Modal>
    </>
  )
}
