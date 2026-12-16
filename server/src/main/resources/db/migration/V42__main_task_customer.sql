-- Замовник головної задачі — замовник послуги (порожньо — замовник проєкту, як і в послузі)
alter table task no force row level security;
alter table service no force row level security;

update task t
set customer_id = s.customer_id
from service s
where s.main_task_id = t.id
  and t.customer_id is distinct from s.customer_id;

alter table task force row level security;
alter table service force row level security;
