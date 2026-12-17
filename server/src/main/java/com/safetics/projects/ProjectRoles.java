package com.safetics.projects;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.safetics.projects.ProjectDtos.ProjectView;

/** Відповідальні проєкту (супервайзери, комірники) — список `project_responsible`, не посада. */
@Component
public class ProjectRoles {

    private final JdbcClient db;
    private final ProjectService projects;

    public ProjectRoles(JdbcClient db, ProjectService projects) {
        this.db = db;
        this.projects = projects;
    }

    /** Поточний користувач — у списку супервайзерів проєкту (відповідальні, крок Г2). */
    public boolean isSupervisor(ProjectView project) {
        return Boolean.TRUE.equals(db.sql("""
                        select exists (select 1 from project_responsible
                                       where project_id = ? and role = 'supervisor' and user_id = app_user_id())
                        """)
                .param(project.id()).query(Boolean.class).single());
    }

    /**
     * Кому автоматично йдуть задачі ролі: зі списку відповідальних — спершу той, хто сьогодні призначений на
     * проєкт, далі за порядком списку; лише з входом і активним членством.
     */
    public UUID holder(String role, ProjectView project) {
        LocalDate today = projects.today(project);
        return db.sql("""
                        select r.user_id
                        from project_responsible r
                                 join membership m on m.company_id = r.company_id and m.user_id = r.user_id and m.status = 'active'
                        where r.project_id = ? and r.role = ? and user_can_login(r.user_id)
                        order by exists (select 1
                                         from personnel p
                                                  join personnel_assignment a on a.personnel_id = p.id
                                         where p.company_id = r.company_id and p.user_id = r.user_id
                                           and a.project_id = r.project_id
                                           and a.start_date <= ? and (a.end_date is null or a.end_date >= ?)) desc,
                                 r.sort_order, r.created_at
                        limit 1
                        """)
                .params(project.id(), role, today, today).query(UUID.class).optional().orElse(null);
    }

    public boolean isSupervisor(UUID projectId) {
        return isSupervisor(projects.get(projectId));
    }
}
