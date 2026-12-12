-- Робочі одиниці (2026-12-12): основне обладнання = «робоча одиниця» — те, що виконує послуги й має зміни,
-- бригади, рапорти й смуги в календарі (бурова, команда розмінування, монтажна бригада).
-- 1. Тип робочої одиниці виконує типи послуг: одна основна + додаткові (asset_type_service). Послугу можна
--    запланувати лише на одиницю, тип якої її виконує.
-- 2. Налаштування змін — у типі одиниці: «Змінний рапорт» (shift_report), «Чек-лист зміни» — якщо є пункти.
--    Задача «Бурова на проєкті» (auto_create = primary_assignment) більше не потрібна: відкриті закриваються,
--    тип архівується, задачі змін лишаються без батьківської, equipment_assignment.task_id видаляється.

-- Міграцію виконує власник схеми: на час оновлення даних FORCE RLS знято
alter table asset_type no force row level security;
alter table service_type no force row level security;
alter table asset no force row level security;
alter table service no force row level security;
alter table task no force row level security;
alter table task_type no force row level security;
alter table task_history no force row level security;

create table asset_type_service (
    company_id      uuid    not null references company (id),
    asset_type_id   uuid    not null,
    service_type_id uuid    not null,
    main            boolean not null default false,
    primary key (asset_type_id, service_type_id),
    foreign key (asset_type_id, company_id) references asset_type (id, company_id) on delete cascade,
    foreign key (service_type_id, company_id) references service_type (id, company_id)
);
create unique index asset_type_service_main_idx on asset_type_service (asset_type_id) where main;
create index asset_type_service_service_idx on asset_type_service (service_type_id);

alter table asset_type add column shift_report boolean not null default true;

-- Основні послуги за кодами шаблонів (перша за рангом — основна, решта — додаткові)
with pairs (unit_code, service_code, rank) as (
    values ('drill_rig', 'drill_hole', 1), ('drill_rig', 'water_well', 2),
           ('service_bay', 'tire_service', 1),
           ('excavator', 'work_site', 1), ('crane', 'work_site', 1),
           ('machine', 'furniture_order', 1), ('installer_team', 'furniture_order', 1)
), found as (
    select at.company_id, at.id as asset_type_id, st.id as service_type_id, p.rank,
           row_number() over (partition by at.id order by p.rank) as n
    from pairs p
             join asset_type at on at.code = p.unit_code and at.category = 'primary'
             join service_type st on st.code = p.service_code and st.company_id = at.company_id
                 and st.archived_at is null
)
insert into asset_type_service (company_id, asset_type_id, service_type_id, main)
select company_id, asset_type_id, service_type_id, n = 1 from found
on conflict do nothing;

-- Пари, що вже є в календарі (задачі послуг з обладнанням) — додаткові послуги, щоб плани лишились коректними
insert into asset_type_service (company_id, asset_type_id, service_type_id, main)
select distinct t.company_id, a.asset_type_id, s.service_type_id, false
from task t
         join asset a on a.id = t.asset_id
         join service s on s.id = t.service_id
where t.asset_id is not null and t.service_id is not null
on conflict do nothing;

-- Тип без основної послуги, але з додатковими: основною стає перша за кодом
update asset_type_service ats
set main = true
where (ats.asset_type_id, ats.service_type_id) in (
    select distinct on (x.asset_type_id) x.asset_type_id, x.service_type_id
    from asset_type_service x join service_type st on st.id = x.service_type_id
    where not exists (select 1 from asset_type_service m where m.asset_type_id = x.asset_type_id and m.main)
    order by x.asset_type_id, st.code
);

-- Задачі «Бурова на проєкті»: відкриті закриваються першим статусом категорії «завершена»
with rig_types as (
    select id from task_type where auto_create = 'primary_assignment'
), closed as (
    update task t
    set status = coalesce((select s ->> 'code'
                           from task_type tt, jsonb_array_elements(tt.statuses) s
                           where tt.id = t.task_type_id and s ->> 'category' = 'done'
                           limit 1), t.status),
        status_category = 'done',
        actual_end = coalesce(actual_end, now()),
        version = version + 1,
        updated_at = now()
    where t.task_type_id in (select id from rig_types) and t.status_category in ('new', 'active', 'review')
    returning t.id, t.company_id
)
insert into task_history (company_id, task_id, action, changes)
select company_id, id, 'status', jsonb_build_object('category', 'done', 'reason', 'work_units') from closed;

-- Задачі змін — без батьківської «Бурової на проєкті»
update task set parent_id = null, updated_at = now()
where parent_id in (select t.id from task t join task_type tt on tt.id = t.task_type_id
                    where tt.auto_create = 'primary_assignment');

update task_type
set auto_create = 'none', archived_at = coalesce(archived_at, now()), updated_at = now()
where auto_create = 'primary_assignment';

alter table equipment_assignment drop column task_id;

alter table asset_type_service enable row level security;
alter table asset_type_service force row level security;
create policy tenant_isolation on asset_type_service
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

alter table asset_type force row level security;
alter table service_type force row level security;
alter table asset force row level security;
alter table service force row level security;
alter table task force row level security;
alter table task_type force row level security;
alter table task_history force row level security;
