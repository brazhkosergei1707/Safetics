import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type Schemas, unwrap } from './client'

export type ShiftReport = Schemas['ShiftReportView']
export type ShiftReportRequest = Schemas['ShiftReportRequest']
export type ReportIssue = Schemas['ReportIssue']

export function useShiftReport(shiftId?: string) {
  return useQuery({
    queryKey: ['shifts', 'report', shiftId],
    queryFn: () => unwrap(api.GET('/api/v1/shifts/{id}/report', { params: { path: { id: shiftId! } } })),
    enabled: !!shiftId,
  })
}

export type ReportSerials = Schemas['ReportSerialsView']

/** «Заміна інструменту»: рядки рапорту й номери для вибору (на буровій / на складах проєкту). */
export function useReportSerials(shiftId?: string) {
  return useQuery({
    queryKey: ['shifts', 'report-serials', shiftId],
    queryFn: () => unwrap(api.GET('/api/v1/shifts/{id}/report/serials', { params: { path: { id: shiftId! } } })),
    enabled: !!shiftId,
  })
}

function useInvalidate() {
  const client = useQueryClient()
  return () => {
    void client.invalidateQueries({ queryKey: ['shifts'] })
    void client.invalidateQueries({ queryKey: ['tasks'] })
    void client.invalidateQueries({ queryKey: ['assets'] })
  }
}

/**
 * Відповідь сервера — одразу в кеш рапорту: інакше наступна дія («Подати» одразу після «Зберегти»)
 * може піти зі старою версією, поки рапорт перечитується (409 stale_version).
 */
function useStoreReport() {
  const client = useQueryClient()
  return (report: ShiftReport, shiftId: string) => client.setQueryData(['shifts', 'report', shiftId], report)
}

export function useSaveShiftReport() {
  const invalidate = useInvalidate()
  const store = useStoreReport()
  return useMutation({
    mutationFn: ({ shiftId, body }: { shiftId: string; body: ShiftReportRequest }) =>
      unwrap(api.PUT('/api/v1/shifts/{id}/report', { params: { path: { id: shiftId } }, body })),
    onSuccess: (report, { shiftId }) => {
      store(report, shiftId)
      invalidate()
    },
  })
}

export function useShiftReportAction() {
  const invalidate = useInvalidate()
  const store = useStoreReport()
  return useMutation({
    mutationFn: ({
      shiftId,
      action,
      version,
      comment,
    }: {
      shiftId: string
      action: 'submit' | 'reopen' | 'agree' | 'approve' | 'return'
      version: number
      /** Обов'язковий для «return» (погоджувач повертає рапорт) */
      comment?: string
    }) => {
      const options = { params: { path: { id: shiftId } }, body: { version } }
      if (action === 'agree') return unwrap(api.POST('/api/v1/shifts/{id}/report/agree', options))
      if (action === 'approve') return unwrap(api.POST('/api/v1/shifts/{id}/report/approve', options))
      if (action === 'return') {
        return unwrap(
          api.POST('/api/v1/shifts/{id}/report/return', { params: { path: { id: shiftId } }, body: { version, comment: comment ?? '' } }),
        )
      }
      return action === 'submit'
        ? unwrap(api.POST('/api/v1/shifts/{id}/report/submit', options))
        : unwrap(api.POST('/api/v1/shifts/{id}/report/reopen', options))
    },
    onSuccess: (report, { shiftId }) => {
      store(report, shiftId)
      invalidate()
    },
  })
}

export function useGenerateShifts(projectId: string) {
  const invalidate = useInvalidate()
  return useMutation({
    mutationFn: (body: Schemas['GenerateShiftsRequest']) =>
      unwrap(api.POST('/api/v1/projects/{projectId}/shifts/generate', { params: { path: { projectId } }, body })),
    onSuccess: invalidate,
  })
}
