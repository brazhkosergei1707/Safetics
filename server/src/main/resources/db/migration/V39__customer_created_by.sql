-- Замовника створює користувач з «Створення замовників» без «Усі замовники компанії» (напр. менеджер):
-- раніше RLS не пускала новий рядок (замовник ще не на проєкті, послузі чи задачі) — 500 при створенні.
-- Тепер автор бачить і змінює створених ним замовників.
alter table customer add column created_by uuid default app_user_id();

drop policy tenant_isolation on customer;
create policy tenant_isolation on customer
    using (company_id = app_company_id()
           and ((select app_has_permission('client.view_all')) or (select app_system())
               or customer.created_by = app_user_id()
               or exists (select 1 from project p where p.customer_id = customer.id)
               or exists (select 1 from service s where s.customer_id = customer.id)
               or exists (select 1 from task t where t.customer_id = customer.id)))
    with check (company_id = app_company_id()
                and ((select app_has_permission('client.view_all')) or (select app_system())
                    or customer.created_by = app_user_id()
                    or exists (select 1 from project p where p.customer_id = customer.id)
                    or exists (select 1 from service s where s.customer_id = customer.id)
                    or exists (select 1 from task t where t.customer_id = customer.id)));
