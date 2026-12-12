-- Тип задачі, що керує статусом послуги, — головний рівно для одного типу послуги (2026-12-12).
-- Тип задачі, спільний для кількох типів послуг (буріння для свердловини й свердловини на воду), копіюється:
-- перший за датою тип послуги лишає наявний, інші отримують копію з кодом «<код>_<код послуги>».
-- Наявні задачі не змінюються (головну задачу визначає service.main_task_id).

alter table service_type no force row level security;
alter table task_type no force row level security;

do $$
declare
    r        record;
    new_code text;
    n        int;
    new_id   uuid;
begin
    for r in
        select st.id as st_id, st.company_id, st.code as st_code, st.task_type_id
        from (select st.*, row_number() over (partition by st.task_type_id order by st.created_at, st.code) as rn
              from service_type st
              where st.task_type_id is not null) st
        where st.rn > 1
    loop
        new_code := left((select code from task_type where id = r.task_type_id), 30) || '_' || left(r.st_code, 19);
        n := 2;
        while exists (select 1 from task_type where company_id = r.company_id and code = new_code) loop
            new_code := left(new_code, 46) || '_' || n;
            n := n + 1;
        end loop;
        insert into task_type (company_id, code, name, statuses, fields, closing_fields, subject_kind, sync_service,
                               children_block_close, rules, auto_create, requires_approval, template_key)
        select company_id, new_code, name, statuses, fields, closing_fields, subject_kind, sync_service,
               children_block_close, rules, auto_create, requires_approval, template_key
        from task_type where id = r.task_type_id
        returning id into new_id;
        update service_type set task_type_id = new_id, updated_at = now() where id = r.st_id;
    end loop;
end $$;

create unique index service_type_task_type_unique on service_type (task_type_id) where task_type_id is not null;

alter table service_type force row level security;
alter table task_type force row level security;
