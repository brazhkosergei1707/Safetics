import { Alert, App, Button, DatePicker, Flex, Form, Input, Modal, Popconfirm, Table, Tag, Typography } from 'antd'
import dayjs, { type Dayjs } from 'dayjs'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { ApiError } from '../../api/client'
import { applyFieldErrors, errorMessage } from '../../api/formErrors'
import { type Project, useCancelOpenTasks, useCloseProject, useOpenTasks } from '../../api/projects'
import { CATEGORY_COLORS, useTaskTypes } from '../../api/tasks'
import { localized } from '../../i18n/localized'
import { TaskDrawer } from '../tasks/TaskDrawer'

/**
 * Закриття проєкту: дата завершення (останній день робіт), потім перевірка задач. Є відкриті — список
 * (клік — картка задачі) і «Скасувати всі відкриті задачі» з коментарем; коли відкритих немає — закрити.
 */
export function ProjectCloseModal({ project, open, onClose }: { project: Project; open: boolean; onClose: () => void }) {
  const { t, i18n } = useTranslation()
  const { message } = App.useApp()
  const [form] = Form.useForm<{ endDate: Dayjs }>()
  const close = useCloseProject()
  const [step, setStep] = useState<'date' | 'tasks'>('date')
  const [endDate, setEndDate] = useState<string>()
  const openTasks = useOpenTasks(project.id, open && step === 'tasks')
  const cancelAll = useCancelOpenTasks(project.id)
  const types = useTaskTypes(true, open && step === 'tasks')
  const [comment, setComment] = useState('')
  const [taskId, setTaskId] = useState<string>()

  // Стан скидається ключем у батьківському компоненті (нове відкриття — новий екземпляр)
  const today = dayjs()
  const planned = project.endDate ? dayjs(project.endDate) : undefined
  const initialEnd = planned && planned.isBefore(today) ? planned : today

  const submit = (date: string) =>
    close.mutate(
      { id: project.id, endDate: date },
      {
        onSuccess: () => {
          message.success(t('common.saved'))
          onClose()
        },
        onError: (error) => {
          if (error instanceof ApiError && error.code === 'project_has_open_tasks') {
            setEndDate(date)
            setStep('tasks')
            void openTasks.refetch()
          } else if (step !== 'date' || !applyFieldErrors(form, error, t)) {
            message.error(errorMessage(error, t))
          }
        },
      },
    )

  const total = openTasks.data?.total ?? 0
  const items = openTasks.data?.items ?? []

  return (
    <>
      <Modal
        open={open}
        title={step === 'date' ? t('projects.close') : t('projects.openTasksTitle', { count: total })}
        onCancel={onClose}
        width={step === 'date' ? 420 : 760}
        destroyOnHidden
        footer={
          step === 'date' ? (
            <Flex justify="flex-end" gap={8}>
              <Button onClick={onClose}>{t('common.cancel')}</Button>
              <Button type="primary" danger loading={close.isPending} onClick={() => form.submit()}>
                {t('projects.close')}
              </Button>
            </Flex>
          ) : (
            <Flex justify="flex-end" gap={8}>
              <Button onClick={onClose}>{t('common.cancel')}</Button>
              <Button
                type="primary"
                danger
                disabled={total > 0 || openTasks.isFetching}
                loading={close.isPending}
                onClick={() => endDate && submit(endDate)}
              >
                {t('projects.close')}
              </Button>
            </Flex>
          )
        }
      >
        {step === 'date' ? (
          <Form form={form} layout="vertical" initialValues={{ endDate: initialEnd }} onFinish={(v) => submit(v.endDate.format('YYYY-MM-DD'))}>
            <Typography.Paragraph type="secondary">{t('projects.closeConfirm')}</Typography.Paragraph>
            <Form.Item
              name="endDate"
              label={t('projects.closeEndDate')}
              extra={t('projects.closeEndDateHint')}
              rules={[{ required: true, message: t('validation.required') }]}
            >
              <DatePicker
                format="DD.MM.YYYY"
                disabledDate={(d) => d.isAfter(dayjs(), 'day') || d.isBefore(dayjs(project.startDate), 'day')}
              />
            </Form.Item>
          </Form>
        ) : (
          <div data-testid="open-tasks">
            {total === 0 && !openTasks.isFetching ? (
              <Alert type="success" showIcon title={t('projects.noOpenTasks')} />
            ) : (
              <>
                <Typography.Paragraph type="secondary">{t('projects.openTasksHint')}</Typography.Paragraph>
                <Table
                  size="small"
                  rowKey="id"
                  loading={openTasks.isFetching}
                  pagination={false}
                  dataSource={items}
                  onRow={(r) => ({ onClick: () => setTaskId(r.id), style: { cursor: 'pointer' } })}
                  columns={[
                    { title: '№', dataIndex: 'number', width: 70, render: (n: number) => `#${n}` },
                    { title: t('tasks.title'), dataIndex: 'title' },
                    {
                      title: t('projects.statusLabel'),
                      render: (_, r) => {
                        const label = (types.data ?? []).find((x) => x.code === r.typeCode)?.statuses.find((x) => x.code === r.status)?.label
                        return (
                          <Tag color={CATEGORY_COLORS[r.statusCategory as keyof typeof CATEGORY_COLORS]}>
                            {label ? localized(label, i18n.language) : r.status}
                          </Tag>
                        )
                      },
                    },
                    { title: t('tasks.assignee'), render: (_, r) => r.assigneeName ?? '—' },
                  ]}
                />
                {total > items.length && (
                  <Typography.Text type="secondary">{t('projects.openTasksMore', { shown: items.length, count: total })}</Typography.Text>
                )}
                <Flex gap={8} align="start" style={{ marginTop: 16 }}>
                  <Input.TextArea
                    rows={2}
                    value={comment}
                    onChange={(e) => setComment(e.target.value)}
                    placeholder={t('projects.cancelAllComment')}
                    aria-label={t('projects.cancelAllComment')}
                  />
                  <Popconfirm
                    title={t('projects.cancelAllConfirm')}
                    disabled={!comment.trim()}
                    onConfirm={() =>
                      cancelAll.mutate(comment, {
                        onSuccess: (r) => {
                          message.success(t('projects.cancelAllDone', { count: r.cancelled }))
                          if (r.skipped > 0) message.warning(t('projects.cancelAllSkipped', { count: r.skipped }))
                          setComment('')
                        },
                        onError: (e) => message.error(errorMessage(e, t)),
                      })
                    }
                  >
                    <Button danger disabled={!comment.trim()} loading={cancelAll.isPending}>
                      {t('projects.cancelAll')}
                    </Button>
                  </Popconfirm>
                </Flex>
              </>
            )}
          </div>
        )}
      </Modal>
      <TaskDrawer
        open={!!taskId}
        project={project}
        types={types.data ?? []}
        taskId={taskId}
        onClose={() => {
          setTaskId(undefined)
          void openTasks.refetch()
        }}
        onOpenTask={setTaskId}
        onAddChild={() => undefined}
      />
    </>
  )
}
