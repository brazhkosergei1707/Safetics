-- Склад, етап 2а: склади (центральний компанії + склади проєкту, можна прив'язати до обладнання), рухи
-- позицій витрат (надходження, списання з рапорту й задачі, інвентаризація). Залишок = сума рухів.
-- Рухи не змінюються: виправлення — новим рухом (сторно). Дозволи warehouse.view і warehouse.manage.

create table warehouse (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid        not null references company (id),
    name        text        not null check (length(trim(name)) between 1 and 100),
    project_id  uuid references project (id),
    asset_id    uuid references asset (id),
    central     boolean     not null default false,
    is_default  boolean     not null default false,
    archived_at timestamptz,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint warehouse_id_company_unique unique (id, company_id),
    constraint warehouse_central_no_project check (not central or (project_id is null and asset_id is null)),
    constraint warehouse_project_or_central check (central or project_id is not null),
    constraint warehouse_default_in_project check (not is_default or project_id is not null)
);
create unique index warehouse_one_central on warehouse (company_id) where central;
create unique index warehouse_one_default on warehouse (project_id) where is_default and archived_at is null;
create index warehouse_project on warehouse (project_id);
alter table warehouse enable row level security;
alter table warehouse force row level security;
create policy tenant_isolation on warehouse
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

-- quantity: + надходження / сторно, − витрата. kind: receipt, report, task, inventory.
create table stock_movement (
    id              uuid primary key default gen_random_uuid(),
    company_id      uuid           not null references company (id),
    warehouse_id    uuid           not null,
    item_id         uuid           not null,
    quantity        numeric(14, 3) not null check (quantity <> 0),
    kind            text           not null check (kind in ('receipt', 'report', 'task', 'inventory')),
    happened_on     date           not null,
    document        text,
    comment         text,
    reversal        boolean        not null default false,
    batch_id        uuid,
    shift_report_id uuid references shift_report (id) on delete set null,
    task_id         uuid references task (id) on delete set null,
    created_by      uuid references app_user (id),
    created_at      timestamptz    not null default now(),
    foreign key (warehouse_id, company_id) references warehouse (id, company_id),
    foreign key (item_id, company_id) references consumable_item (id, company_id)
);
create index stock_movement_balance on stock_movement (warehouse_id, item_id);
create index stock_movement_report on stock_movement (shift_report_id) where shift_report_id is not null;
create index stock_movement_task on stock_movement (task_id) where task_id is not null;
create index stock_movement_date on stock_movement (company_id, happened_on);
alter table stock_movement enable row level security;
alter table stock_movement force row level security;
create policy tenant_isolation on stock_movement
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

-- Центральний склад наявних компаній (нові — створюються при першому зверненні)
alter table company no force row level security;
alter table warehouse no force row level security;
insert into warehouse (company_id, name, central)
select id, 'Центральний склад', true from company
on conflict do nothing;
alter table warehouse force row level security;
alter table company force row level security;

-- ---------------------------------------------------------------- дозволи
alter table role no force row level security;
alter table role_permission no force row level security;

insert into permission (code, description) values
    ('warehouse.view', 'Склад: залишки й рухи (склади проєктів — на видимих проєктах)'),
    ('warehouse.manage', 'Склад: склади, надходження, інвентаризація')
on conflict (code) do nothing;

insert into role_permission (role_id, permission_code, company_id)
select r.id, p.code, r.company_id
from role r
         cross join (values ('warehouse.view'), ('warehouse.manage')) as p(code)
where r.base_code in ('admin', 'director', 'head_manager', 'manager')
on conflict do nothing;

alter table role force row level security;
alter table role_permission force row level security;
