import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type Schemas, unwrap } from './client'

export type PlanView = Schemas['PlanView']
export type PlanItem = Schemas['PlanItemView']
export type PlanRig = Schemas['PlanRig']
export type PlanFact = Schemas['PlanFact']
export type PlanItemRequest = Schemas['PlanItemRequest']
export type PlanWarning = Schemas['PlanWarning']

/** Календар проєкту за період (дати — YYYY-MM-DD, включно). */
export function useProjectPlan(projectId: string, from: string, to: string, enabled = true) {
  return useQuery({
    queryKey: ['plan', projectId, from, to],
    queryFn: () =>
      unwrap(api.GET('/api/v1/projects/{projectId}/plan', { params: { path: { projectId }, query: { from, to } } })),
    placeholderData: keepPreviousData,
    enabled,
  })
}

export type PeoplePlanView = Schemas['PeoplePlanView']
export type PlanPerson = Schemas['PlanPerson']
export type PlanPersonTask = Schemas['PlanPersonTask']
export type PlanCrewFact = Schemas['PlanCrewFact']

/** Календар персоналу: люди проєкту, їхні задачі й участь у бригадах змін за період. */
export function usePeoplePlan(projectId: string, from: string, to: string, enabled = true) {
  return useQuery({
    queryKey: ['plan', 'people', projectId, from, to],
    queryFn: () =>
      unwrap(
        api.GET('/api/v1/projects/{projectId}/plan/people', { params: { path: { projectId }, query: { from, to } } }),
      ),
    placeholderData: keepPreviousData,
    enabled,
  })
}

/** План змінює планові дати послуги й головної задачі. */
function useInvalidatePlan() {
  const client = useQueryClient()
  return () => {
    void client.invalidateQueries({ queryKey: ['plan'] })
    void client.invalidateQueries({ queryKey: ['services'] })
    void client.invalidateQueries({ queryKey: ['tasks'] })
  }
}

export function useSavePlan(projectId: string) {
  const invalidate = useInvalidatePlan()
  return useMutation({
    mutationFn: ({ id, body }: { id?: string; body: PlanItemRequest }) =>
      id
        ? unwrap(api.PUT('/api/v1/plan/{id}', { params: { path: { id } }, body }))
        : unwrap(api.POST('/api/v1/projects/{projectId}/plan', { params: { path: { projectId } }, body })),
    onSuccess: invalidate,
  })
}

export function useDeletePlan() {
  const invalidate = useInvalidatePlan()
  return useMutation({
    mutationFn: (id: string) => unwrap(api.DELETE('/api/v1/plan/{id}', { params: { path: { id } } })),
    onSuccess: invalidate,
  })
}
