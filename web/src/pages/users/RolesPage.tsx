import { Typography } from 'antd'
import { useTranslation } from 'react-i18next'
import { RolesTab } from './RolesTab'

/** Ролі: список ролей компанії, нова роль, дозволи ролі списком (staff.manage). */
export function RolesPage() {
  const { t } = useTranslation()
  return (
    <>
      <Typography.Title level={2} style={{ marginTop: 0 }}>
        {t('nav.roles')}
      </Typography.Title>
      <RolesTab />
    </>
  )
}
