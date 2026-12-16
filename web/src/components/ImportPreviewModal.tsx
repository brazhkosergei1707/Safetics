import { Alert, Flex, Modal, Table, Tag, Typography } from 'antd'
import { useTranslation } from 'react-i18next'
import type { Schemas } from '../api/client'

export type ImportResult = Schemas['ImportResult']
type ImportRow = Schemas['ImportRow']

const ACTION_COLORS: Record<ImportRow['action'], string> = {
  create: 'green',
  update: 'blue',
  unchanged: 'default',
  error: 'red',
}

/**
 * Перевірка імпорту перед записом: «рядок → створити / оновити / без змін / помилка» з причиною.
 * columns — назви колонок файлу для ключів помилок (code → «Код»).
 */
export function ImportPreviewModal({ result, columns, loading, onImport, onClose }: {
  result?: ImportResult
  columns: Record<string, string>
  loading: boolean
  onImport: () => void
  onClose: () => void
}) {
  const { t } = useTranslation()
  const ready = (result?.created ?? 0) + (result?.updated ?? 0)
  return (
    <Modal
      open={!!result}
      title={t('import.previewTitle')}
      width={760}
      onCancel={onClose}
      onOk={onImport}
      okText={t('import.apply', { count: ready })}
      okButtonProps={{ disabled: ready === 0, ...({ 'data-testid': 'import-apply' } as Record<string, string>) }}
      confirmLoading={loading}
      destroyOnHidden
    >
      {result && (
        <Flex vertical gap={12}>
          <Flex gap={8} wrap>
            <Tag color="green">{t('import.created', { count: result.created })}</Tag>
            <Tag color="blue">{t('import.updated', { count: result.updated })}</Tag>
            <Tag>{t('import.unchanged', { count: result.unchanged })}</Tag>
            <Tag color="red">{t('import.failed', { count: result.failed })}</Tag>
          </Flex>
          {result.failed > 0 && <Alert type="warning" showIcon title={t('import.failedHint')} />}
          <Table<ImportRow>
            rowKey="row"
            size="small"
            data-testid="import-preview"
            dataSource={result.rows}
            pagination={{ pageSize: 20, hideOnSinglePage: true }}
            columns={[
              { title: t('import.row'), dataIndex: 'row', width: 70 },
              { title: t('import.key'), dataIndex: 'key' },
              {
                title: t('import.action'),
                key: 'action',
                width: 130,
                render: (_, r) => <Tag color={ACTION_COLORS[r.action]}>{t(`import.actions.${r.action}`)}</Tag>,
              },
              {
                title: t('import.errors'),
                key: 'errors',
                render: (_, r) => (
                  <Typography.Text type="danger">
                    {Object.entries(r.errors)
                      .map(([field, code]) => `${columns[field] ?? field}: ${t(`validation.${code}`, { defaultValue: code })}`)
                      .join('; ')}
                    {r.detail ? ` («${r.detail}»)` : ''}
                  </Typography.Text>
                ),
              },
            ]}
          />
        </Flex>
      )}
    </Modal>
  )
}
