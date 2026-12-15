-- Замовник у задачі: тип задачі вмикає поле («Замовник у задачі»), задача зберігає замовника
-- (у проєкті із замовником — порожньо, показується замовник проєкту).
alter table task_type add column has_customer boolean not null default false;

alter table task add column customer_id uuid;
alter table task add constraint task_customer_fk
    foreign key (customer_id, company_id) references customer (id, company_id);
create index task_customer_idx on task (customer_id) where customer_id is not null;

-- Замовник видимий і через задачі видимих проєктів (як через послуги)
drop policy tenant_isolation on customer;
create policy tenant_isolation on customer
    using (company_id = app_company_id()
           and ((select app_has_permission('client.view_all')) or (select app_system())
               or exists (select 1 from project p where p.customer_id = customer.id)
               or exists (select 1 from service s where s.customer_id = customer.id)
               or exists (select 1 from task t where t.customer_id = customer.id)))
    with check (company_id = app_company_id()
                and ((select app_has_permission('client.view_all')) or (select app_system())
                    or exists (select 1 from project p where p.customer_id = customer.id)
                    or exists (select 1 from service s where s.customer_id = customer.id)
                    or exists (select 1 from task t where t.customer_id = customer.id)));
