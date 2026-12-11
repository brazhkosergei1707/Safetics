-- Ролі компанії (V30) видно лише в контексті компанії. Вибір компанії після входу (контекст «лише
-- користувач») показує роль у кожній компанії — тож користувач бачить ролі своїх членств.
create policy role_member_select on role for select
    using (exists (select 1 from membership m where m.role_id = role.id and m.user_id = app_user_id()));
