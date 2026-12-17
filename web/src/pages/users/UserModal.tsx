import { DeleteOutlined } from '@ant-design/icons'
import { App, Button, Descriptions, Flex, Form, Input, Modal, Popconfirm, Select, Switch, Table, Tabs, Tag, Typography } from 'antd'
import dayjs from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useSession } from '../../api/auth'
import { errorMessage } from '../../api/formErrors'
import { useProjects } from '../../api/projects'
import { OFFICE_BASES, useRoleLabel, useRoles } from '../../api/roles'
import {
  type UserProject,
  useChangeRole,
  useMemberAccess,
  useRenameUser,
  useSaveMemberAccess,
  useSetUserEnabled,
  useUser,
  useUserProjectAction,
  useUserProjects,
} from '../../api/users'
import { localized } from '../../i18n/localized'

/**
 * Картка людини: «Головна» (ім'я, логін-телефон, статус, посада, замовник), «Проєкти» («Усі проєкти» або
 * список з доступом — додати з наявних, прибрати), «Ролі» (основна й додаткові). Себе не змінюють.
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

function MainTab({ userId }: { userId: string }) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const u = useUser(userId).data!
  const self = useIsSelf(userId)
  const rename = useRenameUser()
  const setEnabled = useSetUserEnabled()
  const [form] = Form.useForm<{ fullName: string }>()
  const onError = (e: Error) => message.error(errorMessage(e, t))

  return (
    <Flex vertical gap={16}>
      <Form
        form={form}
        layout="inline"
        initialValues={{ fullName: u.fullName }}
        onFinish={(v) => rename.mutate({ userId, fullName: v.fullName }, { onSuccess: () => message.success(t('common.saved')), onError })}
      >
        <Form.Item name="fullName" label={t('customers.fullName')} rules={[{ required: true, message: t('validation.required') }]}>
          <Input style={{ width: 320 }} maxLength={200} />
        </Form.Item>
        <Form.Item>
          <Button htmlType="submit" loading={rename.isPending}>
            {t('common.save')}
          </Button>
        </Form.Item>
      </Form>
      <Descriptions column={1} size="small" bordered>
        <Descriptions.Item label={t('users.login')}>{u.phone}</Descriptions.Item>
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
        {u.position && <Descriptions.Item label={t('users.position')}>{localized(u.position, i18n.language)}</Descriptions.Item>}
        {u.customerName && <Descriptions.Item label={t('users.customer')}>{u.customerName}</Descriptions.Item>}
        <Descriptions.Item label={t('users.added')}>{dayjs(u.createdAt).format('DD.MM.YYYY')}</Descriptions.Item>
      </Descriptions>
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
  const roles = useRoles()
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
  const officeOptions = (roles.data ?? [])
    .filter((r) => OFFICE_BASES.includes(r.baseCode))
    .map((r) => ({ value: r.code, label: r.custom ? r.name : label(r.code) }))
  const setExtra = (codes: string[]) => save.mutate({ userId, extraRoles: codes, allProjects: !!access.data?.allProjects }, { onError })

  return (
    <Flex vertical gap={12}>
      {self && <Typography.Text type="secondary">{t('users.selfHint')}</Typography.Text>}
      <Flex gap={8} align="center" wrap>
        <Typography.Text strong>{t('users.mainRole')}:</Typography.Text>
        {u.kind === 'office' && !self ? (
          <Select
            style={{ minWidth: 220 }}
            value={u.role}
            options={officeOptions}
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
