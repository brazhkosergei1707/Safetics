package com.safetics.roles;

import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;

import io.swagger.v3.oas.annotations.media.Schema;

/** Ролі компанії й дозволи для екрана «Користувачі» → «Ролі». */
public final class RoleDtos {

    private RoleDtos() {
    }

    /** Дозвіл з переліку: група й кому його можна видати. description — опис з бази (запасний текст). */
    public record PermissionView(
            @NotNull String code,
            @NotNull String group,
            @NotNull @Schema(allowableValues = {"staff", "portal", "both"}) String scope,
            @NotNull String description) {
    }

    /**
     * Роль компанії. custom — створена адміном (інакше копія стандартної ролі; назва — з перекладу за
     * кодом). editable — дозволи можна змінювати (не «Адмін»). permissions — лише дозволи з переліку.
     */
    public record RoleView(
            @NotNull UUID id,
            @NotNull String code,
            @NotNull String name,
            @NotNull String baseCode,
            @NotNull boolean custom,
            @NotNull boolean editable,
            @NotNull List<String> permissions,
            @NotNull List<RoleMember> members) {
    }

    public record RoleMember(@NotNull UUID userId, @NotNull String fullName, @NotNull String status) {
    }

    /** Для показу назви ролі будь-де у вебі (зокрема власних ролей). */
    public record RoleNameView(
            @NotNull String code,
            @NotNull String name,
            @NotNull String baseCode,
            @NotNull boolean custom) {
    }

    /** baseCode — лише при створенні; name — для власних ролей. */
    public record RoleRequest(
            String name,
            String baseCode,
            @NotNull List<String> permissions) {
    }
}
