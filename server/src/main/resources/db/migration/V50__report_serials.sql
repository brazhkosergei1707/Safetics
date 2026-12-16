-- Заміна інструменту в рапорті: «зняв № … (на склад / знос)», «встановив № …» зі складу проєкту. Діє, поки рапорт
-- подано (подано / виправлено / перевірено); повернення в чернетку — відкат (якщо з номером після того нічого не робили).

create table shift_report_serial (
    id         uuid primary key default gen_random_uuid(),
    company_id uuid    not null references company (id),
    report_id  uuid    not null,
    action     text    not null check (action in ('install', 'remove')),
    unit_id    uuid    not null,
    write_off  boolean not null default false,
    comment    text,
    sort_order integer not null default 0,
    foreign key (report_id, company_id) references shift_report (id, company_id) on delete cascade,
    foreign key (unit_id, company_id) references serial_unit (id, company_id)
);
create index shift_report_serial_report on shift_report_serial (report_id);

-- Події номера, створені рапортом (для відкату); порядок подій у межах транзакції — clock_timestamp
alter table serial_unit_event add column shift_report_id uuid references shift_report (id) on delete set null;
create index serial_unit_event_report on serial_unit_event (shift_report_id) where shift_report_id is not null;
alter table serial_unit_event alter column created_at set default clock_timestamp();

alter table shift_report_serial enable row level security;
alter table shift_report_serial force row level security;
create policy tenant_isolation on shift_report_serial
    using (company_id = app_company_id())
    with check (company_id = app_company_id());
