import { DownloadOutlined, UploadOutlined } from '@ant-design/icons'
import { useQueryClient } from '@tanstack/react-query'
import { App, Button, Upload } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { downloadFile, uploadFile } from '../api/files'
import { errorMessage } from '../api/formErrors'
import { type ImportResult, ImportPreviewModal } from './ImportPreviewModal'

/**
 * «Шаблон / експорт» (файл з наявними записами й випадаючими списками) і «Імпорт з Excel»: спершу перевірка
 * (рядок → новий / змінено / без змін / помилка), запис — після підтвердження. path — шлях імпорту;
 * шаблон — `${path}-template`. columns — назви колонок для ключів помилок; invalidate — що оновити після запису.
 */
export function ExcelImportButtons({ path, fileName, columns, invalidate, testId }: {
  path: string
  fileName: string
  columns: Record<string, string>
  invalidate: string[][]
  testId: string
}) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const queryClient = useQueryClient()
  const [file, setFile] = useState<File>()
  const [preview, setPreview] = useState<ImportResult>()
  const [importing, setImporting] = useState(false)
  const run = (source: File, dryRun: boolean) => {
    setImporting(true)
    uploadFile<ImportResult>(path, source, { dryRun: String(dryRun) })
      .then((result) => {
        if (dryRun) {
          setFile(source)
          setPreview(result)
        } else {
          message.success(t('import.done', { created: result.created, updated: result.updated }))
          setPreview(undefined)
          for (const key of invalidate) void queryClient.invalidateQueries({ queryKey: key })
        }
      })
      .catch((e: Error) => message.error(errorMessage(e, t)))
      .finally(() => setImporting(false))
  }
  return (
    <>
      <Button
        icon={<DownloadOutlined />}
        data-testid={`${testId}-template`}
        onClick={() => void downloadFile(`${path}-template`, {}, fileName).catch((e: Error) => message.error(errorMessage(e, t)))}
      >
        {t('import.templateExport')}
      </Button>
      <Upload
        accept=".xlsx,.csv"
        showUploadList={false}
        beforeUpload={(source) => {
          run(source, true)
          return false
        }}
      >
        <Button icon={<UploadOutlined />} loading={importing} data-testid={`${testId}-import`}>
          {t('import.fromExcel')}
        </Button>
      </Upload>
      <ImportPreviewModal
        result={preview}
        loading={importing}
        columns={columns}
        onImport={() => file && run(file, false)}
        onClose={() => setPreview(undefined)}
      />
    </>
  )
}
