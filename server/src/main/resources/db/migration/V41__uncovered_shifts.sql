-- Зміни, які не покриває жодне призначення їхньої одиниці в їхньому проєкті (дати призначення змінили або
-- призначення видалили після створення змін): у календарі їх не видно, а номер «одиниця + дата + зміна» вони
-- займають. Без поданих рапорту й чек-листа, не в закритому місяці, без елементів і коригувань — видаляються
-- разом з бригадою, задачами зміни й чернеткою рапорту. Решта лишається (повідомлення в лозі міграції).
alter table work_shift no force row level security;
alter table work_shift_crew no force row level security;
alter table equipment_assignment no force row level security;
alter table shift_report no force row level security;
alter table shift_checklist no force row level security;
alter table project_month_close no force row level security;
alter table item no force row level security;
alter table monthly_adjustment no force row level security;
alter table task no force row level security;

create temporary table uncovered_shift on commit drop as
select s.id,
       exists (select 1 from project_month_close mc
               where mc.project_id = s.project_id and mc.month = date_trunc('month', s.shift_date)::date)
       or exists (select 1 from shift_report r where r.shift_id = s.id and r.status <> 'draft')
       or exists (select 1 from shift_checklist c where c.shift_id = s.id)
       or exists (select 1 from item i
                  where i.shift_id = s.id
                     or i.task_id in (select t.id from task t where t.work_shift_id = s.id))
       or exists (select 1 from monthly_adjustment ma where ma.corrects_shift_id = s.id) as locked
from work_shift s
where not exists (select 1 from equipment_assignment ea
                  where ea.project_id = s.project_id and ea.asset_id = s.asset_id and ea.exclusive
                    and ea.start_date <= s.shift_date
                    and (ea.end_date is null or ea.end_date >= s.shift_date));

do $$
declare
    kept int;
begin
    select count(*) into kept from uncovered_shift where locked;
    if kept > 0 then
        raise notice 'V41: % змін поза призначеннями мають подані документи — не видалено', kept;
    end if;
end $$;

delete from task where work_shift_id in (select id from uncovered_shift where not locked);
delete from shift_report where shift_id in (select id from uncovered_shift where not locked);
delete from work_shift_crew where shift_id in (select id from uncovered_shift where not locked);
delete from work_shift where id in (select id from uncovered_shift where not locked);

alter table work_shift force row level security;
alter table work_shift_crew force row level security;
alter table equipment_assignment force row level security;
alter table shift_report force row level security;
alter table shift_checklist force row level security;
alter table project_month_close force row level security;
alter table item force row level security;
alter table monthly_adjustment force row level security;
alter table task force row level security;
