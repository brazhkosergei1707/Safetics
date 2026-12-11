-- Зв'язки задачі змінного рапорту з задачами з його журналу часу (2026-12-11).
-- origin = 'report' — зв'язок веде рапорт: оновлюється при кожному збереженні; ручні ('manual') не чіпаються.

alter table task_link add column origin text not null default 'manual' check (origin in ('manual', 'report'));

insert into task_link (company_id, from_task, to_task, kind, origin)
select distinct rt.company_id, rt.id, t.task_id, 'relates', 'report'
from shift_report r
         join task rt on rt.work_shift_id = r.shift_id
         join task_type tt on tt.id = rt.task_type_id and tt.code = 'shift_report'
         join shift_report_time t on t.report_id = r.id
where t.task_id is not null
  and t.task_id <> rt.id
  and not exists (select 1 from task_link l
                  where l.kind = 'relates'
                    and ((l.from_task = rt.id and l.to_task = t.task_id) or (l.from_task = t.task_id and l.to_task = rt.id)));
