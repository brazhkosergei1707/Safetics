import { DownloadOutlined, UploadOutlined } from '@ant-design/icons'
import { App, Button, Flex, Modal, Select, Typography, Upload } from 'antd'
import { useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { downloadFile, uploadFile } from '../../api/files'
import { errorMessage } from '../../api/formErrors'
import type { Project } from '../../api/projects'
import type { ServiceType } from '../../api/services'
import { type ImportResult, ImportPreviewModal } from '../../components/ImportPreviewModal'
import { localized } from '../../i18n/localized'

/**
 * Імпорт послуг проєкту з Excel: тип послуги → шаблон (списки замовників, відповідальних, робочих одиниць і
 * полів типу) → файл → перевірка рядків → «Імпортувати». Кожен рядок — як «Нова послуга».
 */
export function ServiceImportModal({ project, types, open, onClose }: {
  project: Project
  types: ServiceType[]
  open: boolean
  onClose: () => void
}) {
  const { t, i18n } = useTranslation()
  const lang = i18n.language
  const { message } = App.useApp()
  const queryClient = useQueryClient()
  const [typeId, setTypeId] = useState<string>()
  const [file, setFile] = useState<File>()
  const [preview, setPreview] = useState<ImportResult>()
  const [busy, setBusy] = useState(false)
  const selected = typeId ?? (types.length === 1 ? types[0].id : undefined)
  const type = types.find((x) => x.id === selected)
  const path = `/api/v1/projects/${project.id}/services/import`

  const run = (source: File, dryRun: boolean) => {
    if (!selected) return
    setBusy(true)
    uploadFile<ImportResult>(path, source, { typeId: selected, dryRun: String(dryRun) })
      .then((result) => {
        if (dryRun) {
          setFile(source)
          setPreview(result)
        } else {
          message.success(t('import.servicesDone', { count: result.created }))
          setPreview(undefined)
          for (const key of ['services', 'tasks', 'plan']) void queryClient.invalidateQueries({ queryKey: [key] })
          onClose()
        }
      })
      .catch((e: Error) => message.error(errorMessage(e, t)))
      .finally(() => setBusy(false))
  }

  const columns: Record<string, string> = {
    name: t('services.nameColumn'),
    customer: t('projects.customer'),
    plannedStart: t('services.plannedStart'),
    plannedEnd: t('services.plannedEnd'),
    contractQuantity: t('import.contractQuantity'),
    assignee: t('import.assignee'),
    unit: t('import.unit'),
    row: t('import.row'),
    ...Object.fromEntries((type?.fields ?? []).map((f) => [`attributes.${f.key}`, localized(f.label, lang)])),
  }

  return (
    <>
      <Modal open={open} title={t('import.servicesTitle')} footer={null} onCancel={onClose} destroyOnHidden>
        <Flex vertical gap={12}>
          <Typography.Paragraph type="secondary" style={{ margin: 0 }}>
            {t('import.servicesHint')}
          </Typography.Paragraph>
          <Select
            data-testid="service-import-type"
            placeholder={t('import.serviceType')}
            value={selected}
            onChange={setTypeId}
            options={types.map((x) => ({ value: x.id, label: localized(x.name, lang) }))}
          />
          <Flex gap={8} wrap>
            <Button
              icon={<DownloadOutlined />}
              disabled={!selected}
              onClick={() =>
                selected &&
                void downloadFile(`${path}-template`, { typeId: selected }, 'safetics-services.xlsx').catch((e: Error) =>
                  message.error(errorMessage(e, t)),
                )
              }
            >
              {t('import.template')}
            </Button>
            <Upload
              accept=".xlsx,.csv"
              showUploadList={false}
              disabled={!selected}
              beforeUpload={(source) => {
                run(source, true)
                return false
              }}
            >
              <Button type="primary" icon={<UploadOutlined />} loading={busy} disabled={!selected} data-testid="service-import-file">
                {t('import.fromExcel')}
              </Button>
            </Upload>
          </Flex>
        </Flex>
      </Modal>
      <ImportPreviewModal
        result={preview}
        columns={columns}
        loading={busy}
        onImport={() => file && run(file, false)}
        onClose={() => setPreview(undefined)}
      />
    </>
  )
}
