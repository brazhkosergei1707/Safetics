-- Крок Г2: відповідальні в проєкті (супервайзери, комірники) — список користувачів проєкту, а не роль посади.
-- Посада лишається для бригад («може додавати супервайзер»); position.project_role прибрано.

create table project_responsible (
    company_id uuid        not null references company (id),
    project_id uuid        not null,
    role       text        not null check (role in ('supervisor', 'storekeeper')),
    user_id    uuid        not null,
    sort_order integer     not null default 0,
    created_at timestamptz not null default now(),
    created_by uuid references app_user (id),
    primary key (project_id, role, user_id),
    foreign key (project_id, company_id) references project (id, company_id) on delete cascade,
    foreign key (company_id, user_id) references membership (company_id, user_id) on delete cascade
);
create index project_responsible_user_idx on project_responsible (company_id, user_id);

-- Видно в межах компанії (не через видимість проєкту — функції видимості самі читають цю таблицю)
alter table project_responsible enable row level security;
alter table project_responsible force row level security;
create policy tenant_isolation on project_responsible
    using (company_id = app_company_id())
    with check (company_id = app_company_id());

-- Перенесення: хто зараз (або надалі) призначений на посаду з роллю на проєкті й має вхід
alter table personnel no force row level security;
alter table personnel_assignment no force row level security;
alter table position no force row level security;
alter table project_access no force row level security;

insert into project_responsible (company_id, project_id, role, user_id, sort_order)
select distinct on (a.project_id, pos.project_role, p.user_id)
       a.company_id, a.project_id, pos.project_role, p.user_id, 0
from personnel_assignment a
         join personnel p on p.id = a.personnel_id
         join position pos on pos.id = a.position_id
where pos.project_role in ('supervisor', 'storekeeper')
  and p.user_id is not null
  and (a.end_date is null or a.end_date >= current_date)
on conflict do nothing;

insert into project_access (company_id, project_id, user_id)
select r.company_id, r.project_id, r.user_id
from project_responsible r
on conflict do nothing;

alter table project_access force row level security;
alter table position force row level security;
alter table personnel_assignment force row level security;
alter table personnel force row level security;

-- Супервайзер проєкту — у списку відповідальних (без дат: вахти не знімають права)
create or replace function app_is_project_supervisor(p_project_id uuid) returns boolean
    language sql stable as
$$
select exists (select 1
               from project_responsible r
               where r.project_id = p_project_id
                 and r.role = 'supervisor'
                 and r.user_id = app_user_id())
$$;

alter table position drop column project_role;
