import { PlusOutlined } from '@ant-design/icons'
import { App, Button, Flex, Form, Input, Modal, Select, Table, Tag, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useSession } from '../../api/auth'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { OFFICE_BASES, useRoleLabel, useRoles } from '../../api/roles'
import { type CompanyUser, useAddUser, useUsers } from '../../api/users'
import { UserModal } from './UserModal'

interface AddValues {
  phone: string
  fullName: string
  role: string
  password?: string
}

/**
 * Користувачі: усі люди з входом (офіс, виконавці, представники замовника) — пошук, фільтри за роллю й статусом;
 * клік — картка (головна, проєкти, ролі). Ролі й дозволи — окремий екран «Ролі».
 */
export function UsersPage() {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const { data: session } = useSession()
  const users = useUsers()
  const add = useAddUser()
  const [form] = Form.useForm<AddValues>()
  const [open, setOpen] = useState(false)

  const roles = useRoles()
  const label = useRoleLabel()
  // Як раніше: від найменших прав до найбільших, далі власні ролі
  const order = (code: string) => {
    const i = ['manager', 'head_manager', 'director', 'admin'].indexOf(code)
    return i < 0 ? 99 : i
  }
  const roleOptions = (roles.data ?? [])
    .filter((r) => OFFICE_BASES.includes(r.baseCode))
    .sort((a, b) => order(a.code) - order(b.code))
    .map((r) => ({ value: r.code, label: r.custom ? r.name : label(r.code) }))

  const onFinish = (values: AddValues) => {
    add.mutate(values, {
      onSuccess: () => {
        message.success(t('common.saved'))
        setOpen(false)
      },
      onError: (error) => {
        if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
      },
    })
  }

  const [query, setQuery] = useState('')
  const [roleFilter, setRoleFilter] = useState<string>()
  const [statusFilter, setStatusFilter] = useState<string>()
  const [openUser, setOpenUser] = useState<string>()
  const allRoleOptions = (roles.data ?? []).map((r) => ({ value: r.code, label: r.custom ? r.name : label(r.code) }))
  const q = query.trim().toLowerCase()
  const rows = (users.data ?? []).filter(
    (u) =>
      (!q || u.fullName.toLowerCase().includes(q) || u.phone.includes(q)) &&
      (!roleFilter || u.role === roleFilter || u.extraRoles.includes(roleFilter)) &&
      (!statusFilter || u.status === statusFilter),
  )

  const usersTab = (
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
        <Button
          type="primary"
          icon={<PlusOutlined />}
          onClick={() => {
            form.resetFields()
            form.setFieldsValue({ role: 'manager' })
            setOpen(true)
          }}
        >
          {t('users.add')}
        </Button>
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
                {u.status === 'disabled' && <Tag color="red">{t('users.disabled')}</Tag>}
              </Flex>
            ),
          },
          { title: t('customers.phone'), dataIndex: 'phone' },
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
            title: t('users.projects'),
            key: 'projects',
            render: (_, u) =>
              u.allProjects ? (
                <Tag color="gold">{t('users.allProjects')}</Tag>
              ) : u.kind === 'portal' && u.customerName ? (
                <Typography.Text type="secondary">
                  {u.customerName}
                  {u.projects > 0 ? ` + ${u.projects}` : ''}
                </Typography.Text>
              ) : (
                u.projects || '—'
              ),
          },
        ]}
      />
      <UserModal userId={openUser} onClose={() => setOpenUser(undefined)} />
      <Modal
        open={open}
        title={t('users.add')}
        onCancel={() => setOpen(false)}
        onOk={() => form.submit()}
        okText={t('common.save')}
        cancelText={t('common.cancel')}
        confirmLoading={add.isPending}
        destroyOnHidden
      >
        <Form<AddValues> form={form} layout="vertical" onFinish={onFinish} requiredMark="optional">
          <Form.Item name="fullName" label={t('customers.fullName')} rules={[{ required: true, message: t('validation.required') }]}>
            <Input />
          </Form.Item>
          <Form.Item
            name="phone"
            label={t('customers.phone')}
            extra={t('personnel.phoneHint')}
            rules={[{ required: true, message: t('validation.required') }]}
          >
            <Input />
          </Form.Item>
          <Form.Item name="role" label={t('session.role')} rules={[{ required: true }]}>
            <Select options={roleOptions} />
          </Form.Item>
          <Form.Item name="password" label={t('customers.initialPassword')} extra={t('customers.initialPasswordHint')}>
            <Input.Password autoComplete="new-password" />
          </Form.Item>
        </Form>
      </Modal>
    </>
  )

  return (
    <>
      <Typography.Title level={2} style={{ marginTop: 0 }}>
        {t('nav.users')}
      </Typography.Title>
      {usersTab}
    </>
  )
}
