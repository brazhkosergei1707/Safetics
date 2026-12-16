-- Контроль палива: позиції-паливо, норми л/мотогодину на типі обладнання або одиниці (одиниця перекриває тип),
-- допуск відхилення. Очікувана витрата рапорту = Σ (мотогодини лічильника × норма обладнання).

alter table consumable_item add column fuel boolean not null default false;

create table fuel_norm (
    id              uuid primary key default gen_random_uuid(),
    company_id      uuid          not null references company (id),
    asset_type_id   uuid,
    asset_id        uuid,
    liters_per_hour numeric(8, 2) not null check (liters_per_hour > 0),
    tolerance_pct   numeric(5, 1) not null default 15 check (tolerance_pct >= 0 and tolerance_pct <= 100),
    updated_at      timestamptz   not null default now(),
    foreign key (asset_type_id, company_id) references asset_type (id, company_id) on delete cascade,
    foreign key (asset_id, company_id) references asset (id, company_id) on delete cascade,
    constraint fuel_norm_target check ((asset_type_id is null) <> (asset_id is null))
);
create unique index fuel_norm_type_unique on fuel_norm (asset_type_id) where asset_type_id is not null;
create unique index fuel_norm_asset_unique on fuel_norm (asset_id) where asset_id is not null;

-- Останній алерт за рапортом: повторно лише якщо змінилися факт або очікувана витрата
create table fuel_report_alert (
    report_id  uuid primary key,
    company_id uuid           not null references company (id),
    expected   numeric(14, 3) not null,
    fact       numeric(14, 3) not null,
    created_at timestamptz    not null default now(),
    foreign key (report_id, company_id) references shift_report (id, company_id) on delete cascade
);

do $$
    declare
        t text;
    begin
        foreach t in array array ['fuel_norm', 'fuel_report_alert']
            loop
                execute format('alter table %I enable row level security', t);
                execute format('alter table %I force row level security', t);
                execute format('create policy tenant_isolation on %I using (company_id = app_company_id()) with check (company_id = app_company_id())', t);
            end loop;
    end
$$;
