-- «Склад проєкту»: вкладка «Склад» у проєкті — склади цього проєкту (залишки, рухи, серійні), заявки, отримання
-- переміщень на склад проєкту. «Склад: перегляд» (warehouse.view) — екран «Склад» з усіма складами.
alter table role no force row level security;
alter table role_permission no force row level security;

insert into permission (code, description) values
    ('warehouse.project', 'Склад проєкту: залишки, рухи, заявки, отримання переміщень на складах видимих проєктів')
on conflict (code) do nothing;

insert into role_permission (role_id, permission_code, company_id)
select r.id, 'warehouse.project', r.company_id
from role r
where r.base_code in ('admin', 'director', 'head_manager', 'manager')
on conflict do nothing;

alter table role force row level security;
alter table role_permission force row level security;
