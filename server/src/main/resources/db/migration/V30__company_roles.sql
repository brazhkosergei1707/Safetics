-- Ролі й дозволи в інтерфейсі (2026-12-11).
-- 1. Кожна компанія отримує власні копії системних ролей (адмін змінює дозволи ролей своєї компанії,
--    інші компанії не зачеплені). Системні ролі лишаються шаблоном для нових компаній.
-- 2. role.base_code — на основі якої системної ролі: визначає, де роль призначається (офіс / виконавець /
--    портал), і правила за роллю (відповідальний менеджер — base_code = 'manager', останній адмін тощо).
-- 3. Розділені дозволи: client.create, portal.manage, project.assign, project.access, monthly_report.manage.
--
-- ПРАВИЛО для наступних міграцій: дозвіл, доданий системній ролі, додається й усім її копіям —
-- `join role r on r.base_code = '…'` (без умови company_id is null), з company_id ролі в role_permission.

-- Міграцію виконує власник схеми: на час копіювання FORCE RLS знято, щоб він бачив усі компанії
alter table company no force row level security;
alter table role no force row level security;
alter table role_permission no force row level security;
alter table membership no force row level security;

alter table role add column base_code text;
update role set base_code = code where company_id is null;
alter table role add constraint role_base_code_known
    check (base_code in ('admin', 'director', 'head_manager', 'manager', 'worker', 'client_rep', 'client_manager'));

-- ---------------------------------------------------------------- розділені дозволи (системні ролі)

update permission set description = 'Усі замовники компанії (інакше — лише замовники своїх проєктів)'
where code = 'client.view_all';

insert into permission (code, description) values
    ('client.create', 'Замовники: створення, архів і відновлення'),
    ('portal.manage', 'Вхід контактних осіб замовника в портал'),
    ('project.assign', 'Призначення людей і обладнання на проєкт'),
    ('project.access', 'Доступ людей до проєкту'),
    ('monthly_report.manage', 'Місячний звіт: генерація, включення, коригування, надсилання')
on conflict (code) do nothing;

insert into role_permission (role_id, permission_code)
select r.id, 'client.create'
from role r
where r.company_id is null
  and exists (select 1 from role_permission rp where rp.role_id = r.id and rp.permission_code = 'client.view_all')
  and exists (select 1 from role_permission rp where rp.role_id = r.id and rp.permission_code = 'client.edit')
on conflict do nothing;

insert into role_permission (role_id, permission_code)
select r.id, v.code
from role r
         cross join (values ('portal.manage'), ('project.assign'), ('project.access'), ('monthly_report.manage')) as v(code)
where r.company_id is null
  and r.code not in ('client_rep', 'client_manager')
  and exists (select 1 from role_permission rp where rp.role_id = r.id and rp.permission_code = 'project.manage')
on conflict do nothing;

-- ---------------------------------------------------------------- копії ролей у компаніях

-- Від імені власника схеми: компанію створює адмін платформи в контексті нової компанії, а дані
-- для тестів і демо — власник; RLS ролей не має заважати копіюванню.
create function copy_system_roles(p_company_id uuid) returns void
    language plpgsql
    security definer
    set search_path = public
as
$$
begin
    insert into role (company_id, code, name, is_system, base_code)
    select p_company_id, r.code, r.name, false, r.code
    from role r
    where r.company_id is null
    on conflict (company_id, code) do nothing;

    insert into role_permission (role_id, permission_code, company_id)
    select c.id, rp.permission_code, p_company_id
    from role s
             join role_permission rp on rp.role_id = s.id
             join role c on c.company_id = p_company_id and c.code = s.code
    where s.company_id is null
    on conflict do nothing;
end
$$;

select copy_system_roles(id) from company;

alter table role alter column base_code set not null;

-- ---------------------------------------------------------------- останній адмін: роль на основі «admin»

create or replace function protect_last_admin() returns trigger
    language plpgsql
    security definer
    set search_path = public
as
$$
declare
    was_admin   boolean;
    still_admin boolean;
begin
    was_admin := old.status = 'active'
                 and exists (select 1 from role r where r.id = old.role_id and r.base_code = 'admin');
    still_admin := tg_op = 'UPDATE' and new.status = 'active' and new.company_id = old.company_id
                   and exists (select 1 from role r where r.id = new.role_id and r.base_code = 'admin');

    if was_admin and not still_admin and not exists (
        select 1
        from membership m
                 join role r on r.id = m.role_id
        where m.company_id = old.company_id
          and m.id <> old.id
          and r.base_code = 'admin'
          and m.status = 'active'
    ) then
        raise exception 'Company % must keep at least one active admin', old.company_id
            using errcode = 'check_violation', constraint = 'last_admin';
    end if;

    return case when tg_op = 'DELETE' then old else new end;
end
$$;

-- Наявні членства — на копії ролей своєї компанії
update membership m
set role_id = c.id
from role s
         join role c on c.code = s.code and c.company_id is not null
where m.role_id = s.id
  and s.company_id is null
  and c.company_id = m.company_id;

create function company_copy_roles() returns trigger
    language plpgsql
    security definer
    set search_path = public
as
$$
begin
    perform copy_system_roles(new.id);
    return new;
end
$$;

create trigger company_roles_copy
    after insert
    on company
    for each row
execute function company_copy_roles();

-- Членство із системною роллю (демо-дані, тести, старий код) — на копію цієї ролі в компанії
create function membership_use_company_role() returns trigger
    language plpgsql
    security definer
    set search_path = public
as
$$
declare
    copy_id uuid;
begin
    select c.id
    into copy_id
    from role s
             join role c on c.company_id = new.company_id and c.code = s.code
    where s.id = new.role_id
      and s.company_id is null;
    if copy_id is not null then
        new.role_id := copy_id;
    end if;
    return new;
end
$$;

create trigger membership_role_company_copy
    before insert or update of role_id, company_id
    on membership
    for each row
execute function membership_use_company_role();

-- Адмін платформи бачить ролі компаній (список адмінів компаній)
create policy role_platform_select on role for select using ((select app_is_platform_admin()));

alter table company force row level security;
alter table role force row level security;
alter table role_permission force row level security;
alter table membership force row level security;
