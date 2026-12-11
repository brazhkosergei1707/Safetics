-- План обладнання (календар, 2026-12-11): «послуга → основне обладнання, дати з / по» з точністю до дня.
-- Кілька планів на ту саму бурову в один день можливі (перетин — попередження в API, не помилка).
-- Факт рахується з рапортів; план не прив'язаний до змін (зміни на майбутнє ще не існують).
-- Замовник (портал) план не бачить: потрібен дозвіл plan.view.

insert into permission (code, description) values
    ('plan.view', 'План обладнання (календар): перегляд на видимих проєктах'),
    ('plan.edit', 'План обладнання (календар): планування на видимих проєктах (супервайзер проєкту — за посадою)')
on conflict (code) do nothing;

-- Перегляд — усі ролі підрядника, що бачать задачі; планування — ті, хто керує проєктом
insert into role_permission (role_id, permission_code)
select rp.role_id, 'plan.view'
from role_permission rp
         join role r on r.id = rp.role_id
where rp.permission_code = 'task.view' and r.company_id is null
on conflict do nothing;

insert into role_permission (role_id, permission_code)
select rp.role_id, 'plan.edit'
from role_permission rp
         join role r on r.id = rp.role_id
where rp.permission_code = 'project.manage' and r.company_id is null
  and r.code not in ('client_rep', 'client_manager')
on conflict do nothing;

create table equipment_plan (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid        not null references company (id),
    project_id uuid        not null,
    asset_id   uuid        not null,
    service_id uuid        not null,
    start_date date        not null,
    end_date   date        not null,
    note       text,
    version    integer     not null default 1,
    created_by uuid references app_user (id),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    foreign key (project_id, company_id) references project (id, company_id),
    foreign key (asset_id, company_id) references asset (id, company_id),
    foreign key (service_id, company_id) references service (id, company_id) on delete cascade,
    constraint equipment_plan_dates check (end_date >= start_date)
);
create index equipment_plan_project_idx on equipment_plan (project_id, start_date);
create index equipment_plan_asset_idx on equipment_plan (asset_id, start_date);
create index equipment_plan_service_idx on equipment_plan (service_id);

alter table equipment_plan enable row level security;
alter table equipment_plan force row level security;
create policy tenant_isolation on equipment_plan
    using (company_id = app_company_id() and app_can_see_project(project_id)
           and ((select app_has_permission('plan.view')) or (select app_system())))
    with check (company_id = app_company_id() and app_can_see_project(project_id)
                and ((select app_has_permission('plan.view')) or (select app_system())));
