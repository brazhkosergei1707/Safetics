import dayjs, { type Dayjs } from 'dayjs'
import type { Task } from '../../api/tasks'

/** Період задачі: від план. / факт. початку до факт. / план. завершення (YYYY-MM-DD). */
export function taskPeriod(task: Task): [string, string] {
  const day = (v: string) => dayjs(v).format('YYYY-MM-DD')
  const start: string = task.actualStart
    ? day(task.actualStart)
    : (task.plannedStart ?? day(task.createdAt))
  const end: string = task.actualEnd ? day(task.actualEnd) : (task.plannedEnd || task.forecastEnd || start)
  return [start, end < start ? start : end]
}

/** Період [from, to] перетинає вибраний діапазон (порожній кінець — без обмеження). */
export function overlaps([from, to]: [string, string], range: [Dayjs | null, Dayjs | null] | null): boolean {
  if (!range) return true
  const [start, end] = range
  if (start && to < start.format('YYYY-MM-DD')) return false
  if (end && from > end.format('YYYY-MM-DD')) return false
  return true
}
