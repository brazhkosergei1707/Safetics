package com.safetics.roles;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.roles.RoleDtos.PermissionView;
import com.safetics.roles.RoleDtos.RoleNameView;
import com.safetics.roles.RoleDtos.RoleRequest;
import com.safetics.roles.RoleDtos.RoleView;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Ролі компанії й перелік дозволів. Назви ролей — усім учасникам; решта — staff.manage. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "roles")
public class RoleController {

    private final RoleService roles;
    private final RoleImportService imports;

    public RoleController(RoleService roles, RoleImportService imports) {
        this.roles = roles;
        this.imports = imports;
    }

    @GetMapping("/role-names")
    public List<RoleNameView> names() {
        return roles.names();
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAuthority('staff.manage')")
    public List<PermissionView> permissions() {
        return roles.permissions();
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('staff.manage')")
    public List<RoleView> list() {
        return roles.list();
    }

    @PostMapping("/roles")
    @PreAuthorize("hasAuthority('staff.manage')")
    @ResponseStatus(HttpStatus.CREATED)
    public RoleView create(@Valid @RequestBody RoleRequest request) {
        return roles.create(request);
    }

    /** Матриця ролей для Excel: рядок — роль (назва, основа), колонка — дозвіл («так» / порожньо). */
    @GetMapping("/roles/import-template")
    @PreAuthorize("hasAuthority('staff.manage')")
    public org.springframework.http.ResponseEntity<byte[]> importTemplate(
            @org.springframework.web.bind.annotation.RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return com.safetics.core.export.TableImport.download(imports.template(lang));
    }

    /** Імпорт матриці ролей: наявна назва — дозволи, нова — роль на основі; dryRun — лише перевірка. */
    @PostMapping(path = "/roles/import", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('staff.manage')")
    public com.safetics.core.export.ImportDtos.ImportResult importRoles(
            @org.springframework.web.bind.annotation.RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @org.springframework.web.bind.annotation.RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
            @org.springframework.web.bind.annotation.RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return imports.importRoles(com.safetics.core.export.TableImport.read(file), lang, dryRun);
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('staff.manage')")
    public RoleView update(@PathVariable("id") UUID id, @Valid @RequestBody RoleRequest request) {
        return roles.update(id, request);
    }

    @DeleteMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('staff.manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") UUID id) {
        roles.delete(id);
    }
}
