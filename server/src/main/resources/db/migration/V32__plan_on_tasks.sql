-- План обладнання на задачах (2026-12-11): задача послуги з обладнанням і датами = смуга в календарі.
-- 1. Назви головних задач: спершу код послуги, потім дія («WELL_001 Буріння свердловини»).
-- 2. Плани з equipment_plan переносяться в задачі: перший план послуги — у головну задачу (якщо в неї
--    ще немає обладнання), кожен наступний — нова задача того ж типу «… : <обладнання>», пов'язана з
--    головною. Примітка плану — опис задачі. Таблиця equipment_plan більше не потрібна.

-- Міграцію виконує власник схеми: на час перенесення FORCE RLS знято
alter table task no force row level security;
alter table task_link no force row level security;
alter table task_counter no force row level security;
alter table task_type no force row level security;
alter table service no force row level security;
alter table asset no force row level security;
alter table equipment_plan no force row level security;

update task t
set title = left(s.code || ' ' || left(t.title, length(t.title) - length(': ' || s.code)), 300)
from service s
where s.main_task_id = t.id
  and length(t.title) > length(': ' || s.code)
  and right(t.title, length(': ' || s.code)) = ': ' || s.code;

do
$$
    declare
        p            record;
        m            record;
        n            bigint;
        first_status jsonb;
        new_id       uuid;
    begin
        for p in select ep.*, a.code as asset_code, s.main_task_id,
                        row_number() over (partition by ep.service_id order by ep.start_date, ep.created_at) as rn
                 from equipment_plan ep
                          join asset a on a.id = ep.asset_id
                          join service s on s.id = ep.service_id
                 order by ep.service_id, rn
            loop
                if p.main_task_id is null then
                    continue;
                end if;
                select * into m from task where id = p.main_task_id;
                if p.rn = 1 and m.asset_id is null then
                    update task
                    set asset_id      = p.asset_id,
                        planned_start = p.start_date,
                        planned_end   = p.end_date,
                        description   = coalesce(description, p.note),
                        version       = version + 1,
                        updated_at    = now()
                    where id = m.id;
                else
                    insert into task_counter (company_id, last_number)
                    values (p.company_id, 1)
                    on conflict (company_id) do update set last_number = task_counter.last_number + 1
                    returning last_number into n;
                    select tt.statuses -> 0 into first_status from task_type tt where tt.id = m.task_type_id;
                    insert into task (company_id, project_id, task_type_id, number, title, description, status,
                                      status_category, assignee_id, author_id, service_id, asset_id, planned_start,
                                      planned_end, requires_approval, approver_id)
                    values (p.company_id, p.project_id, m.task_type_id, n, left(m.title || ': ' || p.asset_code, 300),
                            p.note, first_status ->> 'code', first_status ->> 'category', m.assignee_id, p.created_by,
                            p.service_id, p.asset_id, p.start_date, p.end_date, m.requires_approval, m.approver_id)
                    returning id into new_id;
                    insert into task_link (company_id, from_task, to_task, kind)
                    values (p.company_id, new_id, m.id, 'relates');
                end if;
            end loop;
    end
$$;

drop table equipment_plan;

-- Календар: задачі послуг на обладнанні за датами
create index task_plan_idx on task (asset_id, planned_start) where service_id is not null and asset_id is not null;

alter table task force row level security;
alter table task_link force row level security;
alter table task_counter force row level security;
alter table task_type force row level security;
alter table service force row level security;
alter table asset force row level security;
