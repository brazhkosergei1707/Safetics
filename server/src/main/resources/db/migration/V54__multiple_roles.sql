-- Крок А переробки доступу: кілька ролей у людини, «Усі проєкти» — позначка людини, дрібніші дозволи складу.
-- membership.role_id лишається основною роллю; membership_role — додаткові. Права людини — об'єднання дозволів
-- усіх її ролей (лише активне членство).

alter table membership no force row level security;
alter table role no force row level security;
alter table role_permission no force row level security;

create table membership_role (
    company_id uuid not null references company (id),
    user_id    uuid not null references app_user (id),
    role_id    uuid not null,
    created_at timestamptz not null default now(),
    primary key (company_id, user_id, role_id),
    foreign key (company_id, user_id) references membership (company_id, user_id) on delete cascade,
    foreign key (role_id, company_id) references role (id, company_id) on delete cascade
);
create index membership_role_role on membership_role (role_id);

alter table membership_role enable row level security;
alter table membership_role force row level security;
create policy tenant_isolation on membership_role
    using (company_id = app_company_id() or user_id = app_user_id())
    with check (company_id = app_company_id());

-- «Усі проєкти» — позначка людини (дозвіл project.access_all у ролі діє, як і раніше)
alter table membership add column all_projects boolean not null default false;
update membership m
set all_projects = true
where exists (select 1 from role_permission rp where rp.role_id = m.role_id and rp.permission_code = 'project.access_all');

-- Ролі людини в компанії: основна + додаткові, якщо членство активне
create function member_role_ids(p_company uuid, p_user uuid) returns setof uuid
    language sql stable as
$$
select m.role_id
from membership m
where m.company_id = p_company and m.user_id = p_user and m.status = 'active'
union
select mr.role_id
from membership_role mr
         join membership m on m.company_id = mr.company_id and m.user_id = mr.user_id
where mr.company_id = p_company and mr.user_id = p_user and m.status = 'active'
$$;

create function member_has_permission(p_company uuid, p_user uuid, p_code text) returns boolean
    language sql stable as
$$
select exists (select 1
               from role_permission rp
               where rp.role_id in (select member_role_ids(p_company, p_user))
                 and rp.permission_code = p_code)
$$;

create function member_all_projects(p_company uuid, p_user uuid) returns boolean
    language sql stable as
$$
select exists (select 1
               from membership m
               where m.company_id = p_company and m.user_id = p_user and m.status = 'active' and m.all_projects)
    or member_has_permission(p_company, p_user, 'project.access_all')
$$;

create or replace function app_has_permission(p_code text) returns boolean
    language sql stable as
$$
select member_has_permission(app_company_id(), app_user_id(), p_code)
$$;

create or replace function app_all_projects() returns boolean
    language sql stable as
$$
select (select app_system()) or member_all_projects(app_company_id(), app_user_id())
$$;

-- ---------------------------------------------------------------- склад: дрібніші дозволи
-- warehouse.manage — налаштування (склади, мінімуми, норми палива); дії — окремими дозволами. Хто мав
-- warehouse.manage, отримує всі.
insert into permission (code, description) values
    ('warehouse.request', 'Склад: заявки — взяти в роботу, скасувати, виконати'),
    ('warehouse.receipt', 'Склад: надходження'),
    ('warehouse.transfer', 'Склад: переміщення — відправити, отримати, скасувати'),
    ('warehouse.inventory', 'Склад: інвентаризація'),
    ('warehouse.serial', 'Склад: серійні одиниці — встановити, зняти, списати')
on conflict (code) do nothing;

insert into role_permission (role_id, permission_code, company_id)
select rp.role_id, p.code, rp.company_id
from role_permission rp
         cross join (values ('warehouse.request'), ('warehouse.receipt'), ('warehouse.transfer'), ('warehouse.inventory'),
                            ('warehouse.serial')) as p(code)
where rp.permission_code = 'warehouse.manage'
on conflict do nothing;

alter table role_permission force row level security;
alter table role force row level security;
alter table membership force row level security;
