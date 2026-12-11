-- Підтвердження задач (2026-12-11): категорія статусу «На перевірці», погоджувач, план. початок обов'язковий.
--
-- Задача з requires_approval при закритті виконавцем переходить у статус категорії review і на погоджувача
-- (approver_id); хто виконав, запам'ятовується в performer_id. Погоджувач переводить у done («Перевірено»)
-- або повертає (active / new) — задача повертається до виконавця.

alter table task drop constraint task_status_category_check;
alter table task add constraint task_status_category_check
    check (status_category in ('new', 'active', 'review', 'done', 'cancelled'));

drop index task_assignee_idx;
create index task_assignee_idx on task (assignee_id) where status_category in ('new', 'active', 'review');

alter table task_type add column requires_approval boolean not null default false;

alter table task add column requires_approval boolean not null default false;
alter table task add column approver_id uuid;
alter table task add column performer_id uuid;
alter table task add foreign key (company_id, approver_id) references membership (company_id, user_id);
alter table task add foreign key (company_id, performer_id) references membership (company_id, user_id);

-- План. початок: у наявних задачах без дати — дата створення
update task set planned_start = created_at::date where planned_start is null;
update task set planned_end = planned_start where planned_end is not null and planned_end < planned_start;
alter table task alter column planned_start set not null;

-- Змінний рапорт: «Подано» — на перевірці, потребує підтвердження
update task_type
set statuses = (select jsonb_agg(case when e ->> 'code' = 'submitted'
                                      then jsonb_set(e, '{category}', '"review"') else e end order by ord)
                from jsonb_array_elements(statuses) with ordinality x(e, ord)),
    requires_approval = true
where code = 'shift_report';

update task t set status_category = 'review', requires_approval = true
from task_type tt
where tt.id = t.task_type_id and tt.code = 'shift_report' and t.status = 'submitted';

update task t set requires_approval = true
from task_type tt
where tt.id = t.task_type_id and tt.code = 'shift_report' and t.status_category in ('new', 'active', 'review');

-- Інші типи з категоріями «в роботі» і «виконано» отримують статус «На перевірці» перед першим «виконано»
update task_type tt
set statuses = (
    select jsonb_agg(e order by ord)
    from (select e, ord::numeric as ord
          from jsonb_array_elements(tt.statuses) with ordinality x(e, ord)
          union all
          select '{"code": "review", "label": {"en": "In review", "uk": "На перевірці", "pt": "Em revisão"},
                   "category": "review", "color": "orange"}'::jsonb,
                 (select min(y.ord) from jsonb_array_elements(tt.statuses) with ordinality y(e, ord)
                  where y.e ->> 'category' = 'done') - 0.5) z)
where tt.code not in ('rig_on_project', 'shift_checklist', 'shift_report')
  and exists (select 1 from jsonb_array_elements(tt.statuses) e where e ->> 'category' = 'active')
  and exists (select 1 from jsonb_array_elements(tt.statuses) e where e ->> 'category' = 'done')
  and not exists (select 1 from jsonb_array_elements(tt.statuses) e
                  where e ->> 'category' = 'review' or e ->> 'code' = 'review');
