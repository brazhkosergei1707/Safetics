-- Крок Г1: «виконавця без входу» немає — кожна людина є користувачем (членство в компанії); картка виконавця
-- (personnel) — профіль користувача 1:1: посада, тип зайнятості, організація; на неї посилаються бригади, табель,
-- призначення, елементи. Телефон необов'язковий: без телефону або пароля людина є в системі, але не входить.

alter table app_user alter column phone drop not null;

-- Людина може увійти: є телефон і пароль (статус облікового запису й членства перевіряються окремо)
create function user_can_login(p_user uuid) returns boolean
    language sql stable as
$$
select exists (select 1 from app_user u where u.id = p_user and u.phone is not null and u.password_hash is not null)
$$;

alter table personnel no force row level security;
alter table membership no force row level security;
alter table role no force row level security;

do $$
    declare
        p        record;
        v_phone  text;
        v_user   uuid;
        v_role   uuid;
    begin
        -- Виконавці без входу → користувачі (телефон уже є в платформі — той самий обліковий запис)
        for p in select * from personnel where user_id is null order by created_at
            loop
                v_phone := null;
                if p.phone is not null and length(regexp_replace(p.phone, '[^0-9]', '', 'g')) >= 7 then
                    v_phone := '+' || regexp_replace(p.phone, '[^0-9]', '', 'g');
                end if;
                v_user := null;
                if v_phone is not null then
                    select id into v_user from app_user where phone = v_phone;
                end if;
                -- Телефон уже належить іншому профілю цієї компанії (дубль) — окрема людина без телефону
                if v_user is not null
                    and exists (select 1 from personnel x where x.company_id = p.company_id and x.user_id = v_user) then
                    v_user := null;
                    v_phone := null;
                end if;
                if v_user is null then
                    insert into app_user (phone, full_name) values (v_phone, p.full_name) returning id into v_user;
                end if;
                if not exists (select 1 from membership m where m.company_id = p.company_id and m.user_id = v_user) then
                    select id into v_role from role where company_id = p.company_id and code = 'worker';
                    insert into membership (company_id, user_id, role_id, status)
                    values (p.company_id, v_user, v_role, case when p.archived_at is null then 'active' else 'disabled' end);
                end if;
                update personnel set user_id = v_user, phone = v_phone, updated_at = now() where id = p.id;
            end loop;
    end
$$;

-- Користувачі без профілю (офіс, виконавці з входом) — профіль; представникам замовника профіль не потрібен
insert into personnel (company_id, full_name, phone, user_id)
select m.company_id, coalesce(nullif(trim(u.full_name), ''), u.phone, '—'), u.phone, m.user_id
from membership m
         join app_user u on u.id = m.user_id
         join role r on r.id = m.role_id
where r.base_code not in ('client_rep', 'client_manager')
  and not exists (select 1 from personnel x where x.company_id = m.company_id and x.user_id = m.user_id);

alter table role force row level security;
alter table membership force row level security;
alter table personnel force row level security;
