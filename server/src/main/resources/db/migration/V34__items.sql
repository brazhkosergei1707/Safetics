-- Елементи (2026-12-12, бізнес-логіка розділ 10): знахідки ВНП, артефакти, зразки керна, проби води.
-- 1. Довідники з ієрархією (категорія → модель) — для поля типу «довідник»; значення лише деактивуються.
-- 2. Тип елемента: поля, статуси з порядком, префікс номера, прапорці (координати, фото, видно замовнику).
-- 3. Елемент: окремо від рапорту, номер у межах послуги × типу (без послуги — проєкту), джерело
--    (рапорт / задача / послуга / картка), «хто знайшов», координати; історія — лише додавання.
-- 4. Зміни елементів у рапорті (створено / новий статус) з індексом рядка журналу — з них рахується
--    обсяг коду виду «з реєстру елементів» (тип і статус — у коді операції).
-- 5. Дозволи item.view (працівники, що бачать задачі) і item.view_client (ролі порталу).

-- Міграцію виконує власник схеми: на час видачі дозволів FORCE RLS знято, щоб він бачив копії ролей
alter table role no force row level security;
alter table role_permission no force row level security;
alter table shift_report_volume no force row level security;

insert into permission (code, description) values
    ('item.view', 'Елементи: перегляд на видимих проєктах'),
    ('item.view_client', 'Елементи в порталі: лише типи «видно замовнику» на проєктах свого замовника')
on conflict (code) do nothing;

-- Системні ролі й усі їх копії в компаніях
insert into role_permission (role_id, permission_code, company_id)
select rp.role_id, 'item.view', r.company_id
from role_permission rp
         join role r on r.id = rp.role_id
where rp.permission_code = 'task.view'
on conflict do nothing;

insert into role_permission (role_id, permission_code, company_id)
select r.id, 'item.view_client', r.company_id
from role r
where r.base_code in ('client_rep', 'client_manager')
on conflict do nothing;

-- ---------------------------------------------------------------- довідники

create table lookup_list (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references company (id),
    code         text        not null check (code ~ '^[a-z][a-z0-9_]{1,49}$'),
    name         jsonb       not null,
    template_key text,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    constraint lookup_list_unique unique (company_id, code),
    constraint lookup_list_id_company_unique unique (id, company_id)
);

create table lookup_value (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid        not null references company (id),
    list_id    uuid        not null,
    parent_id  uuid,
    code       text        not null check (code ~ '^[a-z0-9][a-z0-9_.-]{0,49}$'),
    label      jsonb       not null,
    sort_order integer     not null default 0,
    active     boolean     not null default true,
    created_at timestamptz not null default now(),
    foreign key (list_id, company_id) references lookup_list (id, company_id) on delete cascade,
    foreign key (parent_id, company_id) references lookup_value (id, company_id),
    constraint lookup_value_unique unique (list_id, code),
    constraint lookup_value_id_company_unique unique (id, company_id)
);
create index lookup_value_list_idx on lookup_value (list_id, sort_order);

-- ---------------------------------------------------------------- типи елементів

create table item_type (
    id                   uuid primary key default gen_random_uuid(),
    company_id           uuid        not null references company (id),
    code                 text        not null check (code ~ '^[a-z][a-z0-9_]{1,49}$'),
    name                 jsonb       not null,
    number_prefix        text        not null check (number_prefix ~ '^[A-Z0-9]{1,5}$'),
    fields               jsonb       not null default '[]',
    statuses             jsonb       not null,
    requires_coordinates boolean     not null default false,
    requires_photo       boolean     not null default false,
    client_visible       boolean     not null default false,
    sort_order           integer     not null default 0,
    template_key         text,
    archived_at          timestamptz,
    created_at           timestamptz not null default now(),
    updated_at           timestamptz not null default now(),
    constraint item_type_unique unique (company_id, code),
    constraint item_type_id_company_unique unique (id, company_id)
);

-- ---------------------------------------------------------------- елементи

create table item (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid          not null references company (id),
    type_id     uuid          not null,
    project_id  uuid          not null,
    service_id  uuid,
    seq         integer       not null,
    number      text          not null,
    status      text          not null,
    attributes  jsonb         not null default '{}',
    latitude    numeric(9, 6) check (latitude between -90 and 90),
    longitude   numeric(9, 6) check (longitude between -180 and 180),
    found_at    timestamptz   not null,
    found_by    uuid,
    asset_id    uuid,
    source      text          not null check (source in ('report', 'task', 'service', 'card')),
    shift_id    uuid,
    report_id   uuid,
    task_id     uuid,
    created_by  uuid references app_user (id),
    version     integer       not null default 1,
    created_at  timestamptz   not null default now(),
    updated_at  timestamptz   not null default now(),
    foreign key (type_id, company_id) references item_type (id, company_id),
    foreign key (project_id, company_id) references project (id, company_id),
    foreign key (service_id, company_id) references service (id, company_id),
    foreign key (found_by, company_id) references personnel (id, company_id),
    foreign key (asset_id, company_id) references asset (id, company_id),
    foreign key (shift_id, company_id) references work_shift (id, company_id),
    foreign key (report_id, company_id) references shift_report (id, company_id),
    foreign key (task_id, company_id) references task (id, company_id),
    constraint item_coordinates check ((latitude is null) = (longitude is null)),
    constraint item_id_company_unique unique (id, company_id)
);
create unique index item_number_uq on item (coalesce(service_id, project_id), type_id, number);
create index item_project_idx on item (project_id, found_at);
create index item_service_idx on item (service_id);
create index item_report_idx on item (report_id);
create index item_task_idx on item (task_id);

-- Лічильник номерів: послуга (або проєкт) × тип
create table item_counter (
    company_id uuid    not null references company (id),
    scope_id   uuid    not null,
    type_id    uuid    not null,
    last_seq   integer not null,
    primary key (scope_id, type_id)
);

-- Історія: хто, коли, що змінилось (було → стало), з якого документа. Лише додавання.
create table item_history (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid        not null references company (id),
    item_id    uuid        not null,
    action     text        not null check (action in ('create', 'update', 'status')),
    changes    jsonb       not null default '{}',
    report_id  uuid,
    task_id    uuid,
    author_id  uuid references app_user (id),
    created_at timestamptz not null default now(),
    foreign key (item_id, company_id) references item (id, company_id) on delete cascade
);
create index item_history_item_idx on item_history (item_id, created_at);
revoke update, truncate on item_history from ${appdbuser};

-- Зміни елементів у рапорті: індекс рядка журналу (рядки перестворюються при кожному збереженні)
create table shift_report_item (
    id          uuid primary key default gen_random_uuid(),
    company_id  uuid    not null references company (id),
    report_id   uuid    not null,
    item_id     uuid    not null,
    time_index  integer,
    action      text    not null check (action in ('create', 'status')),
    status_from text,
    status_to   text,
    sort_order  integer not null default 0,
    foreign key (report_id, company_id) references shift_report (id, company_id) on delete cascade,
    foreign key (item_id, company_id) references item (id, company_id) on delete cascade,
    constraint shift_report_item_unique unique (report_id, item_id)
);
create index shift_report_item_item_idx on shift_report_item (item_id);

-- ---------------------------------------------------------------- код операції: обсяг «з реєстру»

alter table activity_code
    add column item_type_id uuid,
    add column item_status  text,
    add foreign key (item_type_id, company_id) references item_type (id, company_id);

alter table shift_report_volume drop constraint shift_report_volume_kind_check;
alter table shift_report_volume add constraint shift_report_volume_kind_check
    check (kind in ('interval', 'quantity', 'items'));
alter table shift_report_volume drop constraint shift_report_volume_kind;
alter table shift_report_volume add constraint shift_report_volume_kind check (
    (kind = 'interval' and depth_from is not null and depth_to > depth_from)
        or (kind in ('quantity', 'items') and depth_from is null and depth_to is null and quantity > 0));

-- ---------------------------------------------------------------- RLS

alter table lookup_list enable row level security;
alter table lookup_list force row level security;
create policy tenant_isolation on lookup_list
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

alter table lookup_value enable row level security;
alter table lookup_value force row level security;
create policy tenant_isolation on lookup_value
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

alter table item_type enable row level security;
alter table item_type force row level security;
create policy tenant_isolation on item_type
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

-- Працівник з item.view — усі елементи видимого проєкту (знахідку однієї команди знешкоджує інша);
-- портал — лише типи «видно замовнику» на проєктах свого замовника; система — усе в компанії
alter table item enable row level security;
alter table item force row level security;
create policy tenant_isolation on item
    using (company_id = app_company_id()
        and ((select app_system())
            or (app_can_see_project(project_id)
                and ((select app_has_permission('item.view'))
                    or ((select app_has_permission('item.view_client'))
                        and exists (select 1 from item_type t where t.id = type_id and t.client_visible))))))
    with check (company_id = app_company_id()
        and ((select app_system()) or (app_can_see_project(project_id) and (select app_has_permission('item.view')))));

alter table item_counter enable row level security;
alter table item_counter force row level security;
create policy tenant_isolation on item_counter
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

alter table item_history enable row level security;
alter table item_history force row level security;
create policy tenant_isolation on item_history
    using (company_id = app_company_id() and exists (select 1 from item i where i.id = item_id))
    with check (company_id = app_company_id() and exists (select 1 from item i where i.id = item_id));

alter table shift_report_item enable row level security;
alter table shift_report_item force row level security;
create policy tenant_isolation on shift_report_item
    using (company_id = app_company_id() and exists (select 1 from shift_report r where r.id = report_id))
    with check (company_id = app_company_id() and exists (select 1 from shift_report r where r.id = report_id));

alter table role force row level security;
alter table role_permission force row level security;
alter table shift_report_volume force row level security;
