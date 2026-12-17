package com.safetics.projects;

import static com.safetics.projects.ProjectFixtures.project;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.safetics.AbstractIntegrationTest;
import com.safetics.TestApi;
import com.safetics.TestApi.Response;

/**
 * Крок Г2: відповідальні проєкту — списки супервайзерів і комірників (не посада). Супервайзер зі списку має
 * права супервайзера; автопризначення — тому зі списку, хто сьогодні на проєкті, інакше першому.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ProjectResponsiblesTest extends AbstractIntegrationTest {

    private static final String PASSWORD = "responsibles-test-password";

    @Value("${local.server.port}")
    int port;

    @Autowired
    PasswordEncoder passwordEncoder;

    TestApi admin;
    TestApi hr;
    TestApi first;
    UUID firstId;
    UUID secondId;
    UUID portalId;
    String project;
    String holeType;

    @BeforeAll
    void setUp() {
        UUID company = addCompany("Responsibles Co");
        String hash = passwordEncoder.encode(PASSWORD);
        addMember(company, "+380679999001", hash, "admin");
        addMember(company, "+380679999002", hash, "head_manager");
        firstId = addMember(company, "+380679999003", hash, "worker");
        secondId = addMember(company, "+380679999004", hash, "worker");
        portalId = addMember(company, "+380679999005", hash, "client_rep");
        admin = TestApi.loggedIn(port, "+380679999001", PASSWORD);
        hr = TestApi.loggedIn(port, "+380679999002", PASSWORD);
        first = TestApi.loggedIn(port, "+380679999003", PASSWORD);
        admin.post("/api/v1/asset-types/install-template", Map.of("templateKey", "exploration-drilling"));
        holeType = admin.get("/api/v1/service-types").list().stream().map(t -> (Map<?, ?>) t)
                .filter(t -> "drill_hole".equals(t.get("code"))).findFirst().orElseThrow().get("id").toString();
        String customer = admin.post("/api/v1/customers", Map.of("name", "Responsibles Customer")).str("id");
        project = admin.post("/api/v1/projects", project("RSP-A", customer)).str("id");
    }

    @Test
    void responsiblesGiveRightsAndAutoAssign() {
        String path = "/api/v1/projects/" + project + "/responsibles";
        // Людина без входу й представник замовника — не можна
        String noLogin = hr.post("/api/v1/users", Map.of("fullName", "No Phone", "role", "worker")).str("userId");
        assertThat(admin.put(path, Map.of("supervisors", List.of(noLogin), "storekeepers", List.of())).field("supervisors[0]"))
                .isEqualTo("no_login");
        assertThat(admin.put(path, Map.of("supervisors", List.of(), "storekeepers", List.of(portalId.toString())))
                .field("storekeepers[0]")).isEqualTo("no_login");

        // До призначення: прав супервайзера немає й проєкт не видно
        assertThat(first.get("/api/v1/projects/" + project).status()).isEqualTo(404);

        Response saved = admin.put(path, Map.of("supervisors", List.of(firstId.toString(), secondId.toString()),
                "storekeepers", List.of(secondId.toString())));
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.str("supervisors[0].userId")).isEqualTo(firstId.toString());
        assertThat(saved.str("supervisors[1].userId")).isEqualTo(secondId.toString());
        assertThat(saved.str("storekeepers[0].userId")).isEqualTo(secondId.toString());

        // Доступ до проєкту й права супервайзера (послуги на своєму проєкті)
        assertThat(first.get("/api/v1/projects/" + project).status()).isEqualTo(200);
        Map<String, Object> hole = new java.util.HashMap<>();
        hole.put("typeId", holeType);
        hole.put("name", "Responsible hole");
        hole.put("attributes", Map.of("plannedDepth", 100, "dip", -60, "coreSize", "HQ"));
        Response bySupervisor = first.post("/api/v1/projects/" + project + "/services", hole);
        assertThat(bySupervisor.status()).as(bySupervisor.toString()).isEqualTo(201);

        // Автопризначення: нікого немає на проєкті — перший у списку
        assertThat(bySupervisor.str("assigneeId")).isEqualTo(firstId.toString());

        // Другий сьогодні на проєкті (вахта) — задачі йдуть йому
        String supervisorPosition = admin.get("/api/v1/positions").list().stream().map(p -> (Map<?, ?>) p)
                .filter(p -> "supervisor".equals(p.get("code"))).findFirst().orElseThrow().get("id").toString();
        Response profile = hr.put("/api/v1/users/" + secondId, Map.of("fullName", "Second Supervisor", "positionId", supervisorPosition));
        assertThat(profile.status()).as(profile.toString()).isEqualTo(200);
        Response assigned = admin.post("/api/v1/projects/" + project + "/personnel-assignments",
                Map.of("personnelId", profile.str("personnelId"), "startDate", LocalDate.now().minusDays(1).toString()));
        assertThat(assigned.status()).as(assigned.toString()).isEqualTo(201);
        hole.put("name", "Second hole");
        assertThat(admin.post("/api/v1/projects/" + project + "/services", hole).str("assigneeId"))
                .as("той, хто сьогодні на проєкті").isEqualTo(secondId.toString());

        // Прибрати зі списку — прав супервайзера більше немає (доступ до проєкту лишається)
        admin.put(path, Map.of("supervisors", List.of(secondId.toString()), "storekeepers", List.of()));
        hole.put("name", "Third hole");
        assertThat(first.post("/api/v1/projects/" + project + "/services", hole).status()).isIn(403, 404);
        assertThat(admin.get("/api/v1/projects/" + project).at("storekeepers")).isEqualTo(List.of());

        // Змінювати відповідальних — project.manage
        assertThat(first.put(path, Map.of("supervisors", List.of(), "storekeepers", List.of())).status()).isEqualTo(403);
    }
}
