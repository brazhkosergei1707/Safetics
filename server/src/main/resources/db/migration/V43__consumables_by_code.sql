-- Позиції витрат: прив'язка до кодів операцій (бентоніт → DRL). Прив'язана позиція вноситься лише під рядком
-- журналу з таким кодом; без прив'язок — загальна (паливо), у розділі «Витрати» рапорту або в задачі.
create table consumable_item_code (
    company_id       uuid not null references company (id),
    item_id          uuid not null,
    activity_code_id uuid not null,
    primary key (item_id, activity_code_id),
    foreign key (item_id, company_id) references consumable_item (id, company_id) on delete cascade,
    foreign key (activity_code_id, company_id) references activity_code (id, company_id) on delete cascade
);
create index consumable_item_code_code on consumable_item_code (activity_code_id);
alter table consumable_item_code enable row level security;
alter table consumable_item_code force row level security;
create policy tenant_isolation on consumable_item_code
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

-- Витрата під рядком журналу: індекс рядка (як у елементів рапорту); порожньо — розділ «Витрати»
alter table shift_report_consumable add column time_index integer check (time_index >= 0);

-- Витрати в задачі (лише загальні позиції)
create table task_consumable (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid           not null references company (id),
    task_id    uuid           not null references task (id) on delete cascade,
    item_id    uuid           not null,
    quantity   numeric(14, 3) not null check (quantity > 0),
    comment    text,
    sort_order integer        not null default 0,
    created_by uuid references app_user (id),
    created_at timestamptz    not null default now(),
    foreign key (item_id, company_id) references consumable_item (id, company_id)
);
create index task_consumable_task on task_consumable (task_id);
alter table task_consumable enable row level security;
alter table task_consumable force row level security;
create policy tenant_isolation on task_consumable
    using (company_id = app_company_id() and exists (select 1 from task t where t.id = task_id))
    with check (company_id = app_company_id() and exists (select 1 from task t where t.id = task_id));
