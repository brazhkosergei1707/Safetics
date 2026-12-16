-- Склад 2б-2: прогноз днів запасу й алерти. Налаштування позиції: термін поставки й страховий запас (днів),
-- мінімальний залишок — для всієї компанії (warehouse_id порожній) або окремого складу (перекриває).
-- stock_alert_state — останній рівень тривоги пари склад × позиція: алерт лише при погіршенні.
create table stock_policy (
    id           uuid primary key default gen_random_uuid(),
    company_id   uuid           not null references company (id),
    warehouse_id uuid,
    item_id      uuid           not null,
    lead_days    integer check (lead_days >= 0),
    safety_days  integer check (safety_days >= 0),
    min_quantity numeric(14, 3) check (min_quantity >= 0),
    updated_at   timestamptz    not null default now(),
    foreign key (warehouse_id, company_id) references warehouse (id, company_id) on delete cascade,
    foreign key (item_id, company_id) references consumable_item (id, company_id) on delete cascade
);
create unique index stock_policy_default on stock_policy (company_id, item_id) where warehouse_id is null;
create unique index stock_policy_warehouse on stock_policy (warehouse_id, item_id) where warehouse_id is not null;

create table stock_alert_state (
    company_id   uuid        not null references company (id),
    warehouse_id uuid        not null,
    item_id      uuid        not null,
    level        text        not null check (level in ('ok', 'warning', 'critical')),
    updated_at   timestamptz not null default now(),
    primary key (warehouse_id, item_id),
    foreign key (warehouse_id, company_id) references warehouse (id, company_id) on delete cascade,
    foreign key (item_id, company_id) references consumable_item (id, company_id) on delete cascade
);

do $$
    declare
        t text;
    begin
        foreach t in array array ['stock_policy', 'stock_alert_state']
            loop
                execute format('alter table %I enable row level security', t);
                execute format('alter table %I force row level security', t);
                execute format('create policy tenant_isolation on %I using (company_id = app_company_id()) with check (company_id = app_company_id())', t);
            end loop;
    end
$$;
