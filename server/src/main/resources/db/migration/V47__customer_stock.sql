-- Склад 2б-3: давальницькі матеріали. Власник залишку — компанія (порожньо) або замовник. Витрата рапорту й
-- задачі списується спершу з залишку замовника проєкту (задачі), решта — з власного. Портал замовника бачить
-- залишки й рух своїх матеріалів (дозвіл warehouse.view_client).
alter table stock_movement add column owner_customer_id uuid;
alter table stock_movement add constraint stock_movement_owner_fk
    foreign key (owner_customer_id, company_id) references customer (id, company_id);
create index stock_movement_owner on stock_movement (owner_customer_id) where owner_customer_id is not null;

alter table stock_transfer add column owner_customer_id uuid;
alter table stock_transfer add constraint stock_transfer_owner_fk
    foreign key (owner_customer_id, company_id) references customer (id, company_id);

alter table role no force row level security;
alter table role_permission no force row level security;

insert into permission (code, description) values
    ('warehouse.view_client', 'Склад у порталі: залишки й рух матеріалів свого замовника')
on conflict (code) do nothing;

insert into role_permission (role_id, permission_code, company_id)
select r.id, 'warehouse.view_client', r.company_id
from role r
where r.base_code in ('client_rep', 'client_manager')
on conflict do nothing;

alter table role force row level security;
alter table role_permission force row level security;
