-- Серійні одиниці (коронки, розширювачі): позиції з serial_tracked. Залишок серійної позиції на складі = кількість
-- її номерів «на складі» там; усі рухи таких позицій — через операції з номерами. Встановлена на обладнання
-- одиниця йде зі складу (рух install, −1), знята на склад — uninstall (+1), списання зі складу — write_off (−1).

create table serial_unit (
    id                uuid primary key default gen_random_uuid(),
    company_id        uuid        not null references company (id),
    item_id           uuid        not null,
    serial_no         text        not null check (length(trim(serial_no)) between 1 and 100),
    owner_customer_id uuid,
    status            text        not null check (status in ('in_stock', 'in_transit', 'installed', 'written_off')),
    warehouse_id      uuid,       -- на складі; встановлена / в дорозі — склад, звідки пішла
    asset_id          uuid,       -- встановлена на обладнання
    transfer_id       uuid references stock_transfer (id),
    received_on       date        not null,
    installed_on      date,
    written_off_on    date,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    foreign key (item_id, company_id) references consumable_item (id, company_id),
    foreign key (owner_customer_id, company_id) references customer (id, company_id),
    foreign key (warehouse_id, company_id) references warehouse (id, company_id),
    foreign key (asset_id, company_id) references asset (id, company_id),
    constraint serial_unit_id_company_unique unique (id, company_id),
    constraint serial_unit_place check (status <> 'installed' or asset_id is not null),
    constraint serial_unit_stock check (status <> 'in_stock' or warehouse_id is not null)
);
create unique index serial_unit_number_unique on serial_unit (item_id, lower(serial_no));
create index serial_unit_warehouse on serial_unit (warehouse_id, item_id) where status = 'in_stock';
create index serial_unit_asset on serial_unit (asset_id) where status = 'installed';
create index serial_unit_transfer on serial_unit (transfer_id) where transfer_id is not null;

-- Історія номера
create table serial_unit_event (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid        not null references company (id),
    unit_id      uuid        not null,
    kind         text        not null check (kind in ('receipt', 'transfer_out', 'transfer_in', 'transfer_lost', 'transfer_cancel',
                                                      'install', 'remove', 'write_off', 'inventory_found', 'inventory_lost')),
    happened_on  date        not null,
    warehouse_id uuid references warehouse (id),
    asset_id     uuid references asset (id),
    transfer_id  uuid references stock_transfer (id),
    comment      text,
    created_by   uuid references app_user (id),
    created_at   timestamptz not null default now(),
    foreign key (unit_id, company_id) references serial_unit (id, company_id) on delete cascade
);
create index serial_unit_event_unit on serial_unit_event (unit_id, created_at);

-- Рухи номерів
alter table stock_movement drop constraint stock_movement_kind_check;
alter table stock_movement add constraint stock_movement_kind_check
    check (kind in ('receipt', 'report', 'task', 'inventory', 'transfer_out', 'transfer_in', 'install', 'uninstall', 'write_off'));
alter table stock_movement add column serial_unit_id uuid references serial_unit (id);

do $$
    declare
        t text;
    begin
        foreach t in array array ['serial_unit', 'serial_unit_event']
            loop
                execute format('alter table %I enable row level security', t);
                execute format('alter table %I force row level security', t);
                execute format('create policy tenant_isolation on %I using (company_id = app_company_id()) with check (company_id = app_company_id())', t);
            end loop;
    end
$$;
