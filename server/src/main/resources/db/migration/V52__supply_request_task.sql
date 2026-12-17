-- Заявка на постачання: відповідальний і задача «Заявка на постачання» в проєкті складу (статуси синхронізуються)
alter table supply_request add column assignee_id uuid references app_user (id);
alter table supply_request add column task_id uuid references task (id) on delete set null;
create index supply_request_task on supply_request (task_id) where task_id is not null;
