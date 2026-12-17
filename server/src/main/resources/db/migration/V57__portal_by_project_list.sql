-- Крок В: представник замовника — звичайний користувач зі списком проєктів. Проєкт видно лише за «Усі проєкти»
-- або за записом у project_access; гілку «контактна особа замовника проєкту» прибрано.

-- Нічого не втрачаємо: кожен представник з входом отримує явний доступ до наявних проєктів свого замовника
alter table project no force row level security;
alter table customer_contact no force row level security;
alter table project_access no force row level security;

insert into project_access (company_id, project_id, user_id)
select distinct p.company_id, p.id, cc.user_id
from customer_contact cc
         join project p on p.company_id = cc.company_id and p.customer_id = cc.customer_id
         join membership m on m.company_id = cc.company_id and m.user_id = cc.user_id
where cc.user_id is not null
  and cc.archived_at is null
on conflict do nothing;

alter table project_access force row level security;
alter table customer_contact force row level security;
alter table project force row level security;

create or replace function app_sees_project(p_project_id uuid, p_customer_id uuid) returns boolean
    language sql stable as
$$
select (select app_all_projects())
    or exists (select 1
               from project_access pa
               where pa.project_id = p_project_id
                 and pa.user_id = app_user_id())
$$;
