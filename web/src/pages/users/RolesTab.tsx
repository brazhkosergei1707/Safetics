import { DeleteOutlined, PlusOutlined } from '@ant-design/icons'
import {
  Alert,
  App,
  Button,
  Drawer,
  Flex,
  Form,
  Input,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { ExcelImportButtons } from '../../components/ExcelImportButtons'
import {
  PERMISSION_GROUPS,
  PORTAL_BASES,
  type PermissionInfo,
  type Role,
  useDeleteRole,
  usePermissionCatalog,
  useRoleLabel,
  useRoles,
  useSaveRole,
} from '../../api/roles'

/** Основи для нової ролі: усі стандартні, крім «Адміна». */
const BASES = ['director', 'head_manager', 'manager', 'worker', 'client_rep', 'client_manager']

type DrawerState = { open: false } | { open: true; role?: Role }

/**
 * Ролі компанії: стандартні (копії для цієї компанії) і власні. Адмін ставить дозволи галочками;
 * «Адмін» лише для перегляду. Нові дозволи діють після оновлення сесії (до 15 хв) або входу.
 */
export function RolesTab() {
  const { t } = useTranslation()
  const roles = useRoles()
  const label = useRoleLabel()
  const [drawer, setDrawer] = useState<DrawerState>({ open: false })

  return (
    <>
      <Flex justify="space-between" align="center" style={{ marginBottom: 8 }} wrap gap={8}>
        <Typography.Text type="secondary">{t('rolesAdmin.hint')}</Typography.Text>
        <Flex gap={8} wrap>
          <ExcelImportButtons
            path="/api/v1/roles/import"
            fileName="safetics-roles.xlsx"
            testId="roles-excel"
            invalidate={[['roles'], ['users']]}
            columns={{ name: t('rolesAdmin.name'), baseCode: t('rolesAdmin.base'), permissions: t('rolesAdmin.permissions') }}
          />
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setDrawer({ open: true })}>
            {t('rolesAdmin.add')}
          </Button>
        </Flex>
      </Flex>
      <Table<Role>
        rowKey="id"
        size="middle"
        pagination={false}
        loading={roles.isPending}
        dataSource={roles.data ?? []}
        onRow={(role) => ({ onClick: () => setDrawer({ open: true, role }), style: { cursor: 'pointer' } })}
        columns={[
          {
            title: t('rolesAdmin.name'),
            key: 'name',
            render: (_, r) => (
              <Space>
                <Typography.Link data-testid={`role-${r.code}`}>{r.custom ? r.name : label(r.code)}</Typography.Link>
                {r.custom && <Tag>{t('rolesAdmin.custom')}</Tag>}
                {!r.editable && <Tag color="gold">{t('rolesAdmin.allPermissions')}</Tag>}
              </Space>
            ),
          },
          {
            title: t('rolesAdmin.base'),
            key: 'base',
            render: (_, r) => (r.custom ? label(r.baseCode) : '—'),
          },
          {
            title: t('rolesAdmin.kind'),
            key: 'kind',
            render: (_, r) => t(`rolesAdmin.kinds.${kindOf(r.baseCode)}`),
          },
          { title: t('rolesAdmin.members'), key: 'members', render: (_, r) => r.members.length },
          { title: t('rolesAdmin.permissionsCount'), key: 'permissions', render: (_, r) => r.permissions.length },
        ]}
      />
      <RoleDrawer state={drawer} roles={roles.data ?? []} onClose={() => setDrawer({ open: false })} />
    </>
  )
}

/** Ключ перекладу дозволу: крапки — роздільник ключів i18next. */
function permKey(code: string) {
  return code.replace(/\./g, '_')
}

function kindOf(base: string): 'office' | 'worker' | 'portal' {
  if (PORTAL_BASES.includes(base)) return 'portal'
  return base === 'worker' ? 'worker' : 'office'
}

/** Дозвіл підходить виду ролі: портал — лише дозволи порталу. */
function fits(p: PermissionInfo, base: string) {
  return p.scope === 'both' || (p.scope === 'portal') === PORTAL_BASES.includes(base)
}

interface Values {
  name?: string
  baseCode?: string
  permissions: string[]
}

function RoleDrawer({ state, roles, onClose }: { state: DrawerState; roles: Role[]; onClose: () => void }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const label = useRoleLabel()
  const catalog = usePermissionCatalog(state.open)
  const save = useSaveRole()
  const remove = useDeleteRole()
  const [form] = Form.useForm<Values>()
  const role = state.open ? state.role : undefined
  const isNew = state.open && !role
  const editable = isNew || !!role?.editable
  const baseWatch = Form.useWatch('baseCode', form)
  const base = role?.baseCode ?? baseWatch ?? 'manager'
  const available = (catalog.data ?? []).filter((p) => fits(p, base))

  const initialValues: Values = role
    ? { name: role.name, permissions: role.permissions }
    : { baseCode: 'manager', permissions: roles.find((r) => r.code === 'manager')?.permissions ?? [] }

  const onBaseChange = (code: string) => {
    const source = roles.find((r) => r.code === code)
    form.setFieldValue('permissions', source?.permissions ?? [])
  }

  const onFinish = (values: Values) =>
    save.mutate(
      {
        id: role?.id,
        body: {
          name: values.name,
          baseCode: isNew ? values.baseCode : undefined,
          permissions: values.permissions.filter((code) => available.some((p) => p.code === code)),
        },
      },
      {
        onSuccess: () => {
          message.success(t('rolesAdmin.saved'))
          onClose()
        },
        onError: (error) => {
          if (!applyFieldErrors(form, error, t)) message.error(errorMessage(error, t))
        },
      },
    )

  const title = isNew ? t('rolesAdmin.add') : role?.custom ? role.name : label(role?.code)

  return (
    <Drawer
      open={state.open}
      title={title}
      size={640}
      onClose={onClose}
      destroyOnHidden
      extra={
        <Space>
          {role?.custom && (
            <Popconfirm
              title={t('rolesAdmin.deleteConfirm')}
              onConfirm={() =>
                remove.mutate(role.id, {
                  onSuccess: onClose,
                  onError: (error) => message.error(errorMessage(error, t)),
                })
              }
            >
              <Button danger loading={remove.isPending}>
                {t('common.delete')}
              </Button>
            </Popconfirm>
          )}
          {editable && (
            <Button type="primary" loading={save.isPending} onClick={() => form.submit()}>
              {t('common.save')}
            </Button>
          )}
        </Space>
      }
    >
      {!editable && <Alert type="info" showIcon title={t('rolesAdmin.adminReadOnly')} style={{ marginBottom: 16 }} />}
      {editable && <Alert type="info" showIcon title={t('rolesAdmin.tokenHint')} style={{ marginBottom: 16 }} />}
      <Form<Values> form={form} name="role" layout="vertical" onFinish={onFinish} initialValues={initialValues} preserve={false}>
        {(isNew || role?.custom) && (
          <Form.Item name="name" label={t('rolesAdmin.name')} rules={[{ required: true, message: t('validation.required') }]}>
            <Input maxLength={100} />
          </Form.Item>
        )}
        {isNew && (
          <Form.Item name="baseCode" label={t('rolesAdmin.base')} extra={t('rolesAdmin.baseHint')}>
            <Select
              data-testid="role-base"
              onChange={onBaseChange}
              options={BASES.map((code) => ({ value: code, label: label(code) }))}
            />
          </Form.Item>
        )}
        {role && (
          <Typography.Paragraph type="secondary">
            {t('rolesAdmin.membersList')}:{' '}
            {role.members.length === 0 ? '—' : role.members.map((m) => m.fullName).join(', ')}
          </Typography.Paragraph>
        )}
        <Form.Item name="permissions" label={t('rolesAdmin.permissionsList')}>
          <PermissionTable available={available} disabled={!editable} />
        </Form.Item>
      </Form>
    </Drawer>
  )
}

/**
 * Дозволи ролі списком: рядок — група, дозвіл з поясненням, «Прибрати»; новий рядок — вибір з дозволів, яких
 * у ролі ще немає (за групами).
 */
function PermissionTable({ value = [], onChange, available, disabled }: {
  value?: string[]
  onChange?: (value: string[]) => void
  available: PermissionInfo[]
  disabled: boolean
}) {
  const { t } = useTranslation()
  const order = (p: PermissionInfo) => PERMISSION_GROUPS.indexOf(p.group as (typeof PERMISSION_GROUPS)[number])
  const name = (p: PermissionInfo) => t(`permissions.${permKey(p.code)}.name`, { defaultValue: p.description })
  const rows = available.filter((p) => value.includes(p.code)).sort((a, b) => order(a) - order(b))
  const free = available.filter((p) => !value.includes(p.code))
  const options = PERMISSION_GROUPS.map((group) => ({
    label: t(`permissionGroups.${group}`),
    title: group,
    options: free.filter((p) => p.group === group).map((p) => ({ value: p.code, label: name(p) })),
  })).filter((g) => g.options.length > 0)

  return (
    <Flex vertical gap={8}>
      <Table<PermissionInfo>
        rowKey="code"
        size="small"
        pagination={false}
        data-testid="role-permissions"
        dataSource={rows}
        locale={{ emptyText: t('rolesAdmin.noPermissions') }}
        columns={[
          { title: t('rolesAdmin.group'), key: 'group', width: 140, render: (_, p) => t(`permissionGroups.${p.group}`) },
          {
            title: t('rolesAdmin.permission'),
            key: 'name',
            render: (_, p) => (
              <Flex vertical>
                <span>{name(p)}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {t(`permissions.${permKey(p.code)}.hint`, { defaultValue: '' })}
                </Typography.Text>
              </Flex>
            ),
          },
          ...(disabled
            ? []
            : [
                {
                  key: 'remove',
                  width: 48,
                  render: (_: unknown, p: PermissionInfo) => (
                    <Button
                      size="small"
                      type="text"
                      danger
                      icon={<DeleteOutlined />}
                      aria-label={t('common.delete')}
                      onClick={() => onChange?.(value.filter((code) => code !== p.code))}
                    />
                  ),
                },
              ]),
        ]}
      />
      {!disabled && free.length > 0 && (
        <Select<string>
          showSearch={{ optionFilterProp: 'label' }}
          value={null as unknown as string}
          placeholder={t('rolesAdmin.addPermission')}
          options={options}
          onChange={(code) => onChange?.([...value, code])}
          data-testid="role-permission-add"
        />
      )}
    </Flex>
  )
}
