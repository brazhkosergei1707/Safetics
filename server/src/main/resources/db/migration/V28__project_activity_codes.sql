-- Коди операцій проєкту (2026-12-11): довідник компанії — усі можливі коди (зокрема «СПО оплачуване» і
-- «СПО неоплачуване»), проєкт обирає потрібні; у рапорті проєкту — лише його коди.
-- Наявні проєкти отримують усі активні коди компанії; новий проєкт стартує з порожнім списком.

create table project_activity_code (
    company_id       uuid        not null references company (id),
    project_id       uuid        not null,
    activity_code_id uuid        not null,
    created_by       uuid references app_user (id),
    created_at       timestamptz not null default now(),
    primary key (project_id, activity_code_id),
    foreign key (project_id, company_id) references project (id, company_id) on delete cascade,
    foreign key (activity_code_id, company_id) references activity_code (id, company_id)
);
create index project_activity_code_code_idx on project_activity_code (activity_code_id);

insert into project_activity_code (company_id, project_id, activity_code_id)
select p.company_id, p.id, ac.id
from project p
         join activity_code ac on ac.company_id = p.company_id and ac.archived_at is null;

alter table project_activity_code enable row level security;
alter table project_activity_code force row level security;
create policy tenant_isolation on project_activity_code
    using (company_id = app_company_id() and app_can_see_project(project_id))
    with check (company_id = app_company_id() and app_can_see_project(project_id));
