-- Задачі зміни («Чек-лист зміни», «Змінний рапорт»): план початку й завершення — день зміни
-- (раніше завершення — «завтра» від дня створення). Лише незакриті задачі; закриті — історія.
alter table task no force row level security;
alter table task_type no force row level security;
alter table work_shift no force row level security;

update task t
set planned_start = ws.shift_date,
    planned_end   = ws.shift_date
from work_shift ws, task_type tt
where ws.id = t.work_shift_id
  and tt.id = t.task_type_id
  and tt.code in ('shift_checklist', 'shift_report')
  and t.status_category not in ('done', 'cancelled')
  and (t.planned_start is distinct from ws.shift_date or t.planned_end is distinct from ws.shift_date);

alter table task force row level security;
alter table task_type force row level security;
alter table work_shift force row level security;
