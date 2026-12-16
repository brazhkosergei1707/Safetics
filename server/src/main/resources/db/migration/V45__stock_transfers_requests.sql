-- Склад, етап 2б-1: переміщення склад → склад (відправлено → отримано / скасовано; розбіжність при отриманні —
-- задача менеджеру) і заявки на постачання (створено → в роботі → частково виконано → виконано / скасовано),
-- які виконуються переміщенням або надходженням.

create table supply_request (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references company (id),
    number       integer     not null,
    warehouse_id uuid        not null,
    needed_by    date,
    status       text        not null default 'created'
        check (status in ('created', 'in_progress', 'partial', 'done', 'cancelled')),
    comment      text,
    created_by   uuid references app_user (id),
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    constraint supply_request_number unique (company_id, number),
    constraint supply_request_id_company_unique unique (id, company_id),
    foreign key (warehouse_id, company_id) references warehouse (id, company_id)
);

create table supply_request_line (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid           not null references company (id),
    request_id uuid           not null,
    item_id    uuid           not null,
    quantity   numeric(14, 3) not null check (quantity > 0),
    received   numeric(14, 3) not null default 0,
    sort_order integer        not null default 0,
    foreign key (request_id, company_id) references supply_request (id, company_id) on delete cascade,
    foreign key (item_id, company_id) references consumable_item (id, company_id)
);

create table stock_transfer (
    id                 uuid primary key default gen_random_uuid(),
    company_id         uuid        not null references company (id),
    number             integer     not null,
    from_warehouse_id  uuid        not null,
    to_warehouse_id    uuid        not null,
    status             text        not null default 'sent' check (status in ('sent', 'received', 'cancelled')),
    sent_on            date        not null,
    expected_on        date,
    received_on        date,
    comment            text,
    request_id         uuid,
    discrepancy_task_id uuid references task (id) on delete set null,
    created_by         uuid references app_user (id),
    received_by        uuid references app_user (id),
    created_at         timestamptz not null default now(),
    updated_at         timestamptz not null default now(),
    constraint stock_transfer_number unique (company_id, number),
    constraint stock_transfer_id_company_unique unique (id, company_id),
    constraint stock_transfer_two_warehouses check (from_warehouse_id <> to_warehouse_id),
    foreign key (from_warehouse_id, company_id) references warehouse (id, company_id),
    foreign key (to_warehouse_id, company_id) references warehouse (id, company_id),
    foreign key (request_id, company_id) references supply_request (id, company_id)
);

create table stock_transfer_line (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid           not null references company (id),
    transfer_id uuid          not null,
    item_id    uuid           not null,
    quantity   numeric(14, 3) not null check (quantity > 0),
    received   numeric(14, 3) check (received >= 0),
    reason     text,
    sort_order integer        not null default 0,
    foreign key (transfer_id, company_id) references stock_transfer (id, company_id) on delete cascade,
    foreign key (item_id, company_id) references consumable_item (id, company_id)
);

-- Рухи переміщення: transfer_out (відправлено, −; сторно при скасуванні), transfer_in (отримано, +)
alter table stock_movement drop constraint stock_movement_kind_check;
alter table stock_movement add constraint stock_movement_kind_check
    check (kind in ('receipt', 'report', 'task', 'inventory', 'transfer_out', 'transfer_in'));
alter table stock_movement add column transfer_id uuid references stock_transfer (id);
alter table stock_movement add column request_id uuid references supply_request (id);
create index stock_movement_transfer on stock_movement (transfer_id) where transfer_id is not null;

do $$
    declare
        t text;
    begin
        foreach t in array array ['supply_request', 'supply_request_line', 'stock_transfer', 'stock_transfer_line']
            loop
                execute format('alter table %I enable row level security', t);
                execute format('alter table %I force row level security', t);
                execute format('create policy tenant_isolation on %I using (company_id = app_company_id()) with check (company_id = app_company_id())', t);
            end loop;
    end
$$;
