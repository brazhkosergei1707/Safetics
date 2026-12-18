package com.safetics.core.auth;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.safetics.core.export.ImportDtos.ImportResult;
import com.safetics.core.export.TableImport;

import io.swagger.v3.oas.annotations.tags.Tag;

/** Користувачі через Excel: шаблон з усіма людьми компанії (крім представників замовника) й імпорт. */
@RestController
@RequestMapping("/api/v1/users")
@Tag(name = "users")
@PreAuthorize("hasAnyAuthority('staff.manage', 'personnel.manage')")
public class UserImportController {

    private final UserImportService imports;

    public UserImportController(UserImportService imports) {
        this.imports = imports;
    }

    /** Шаблон / експорт: наявні люди й випадаючі списки (роль, посада, зайнятість, статус, «Усі проєкти»). */
    @GetMapping("/import-template")
    public ResponseEntity<byte[]> template(@RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return TableImport.download(imports.template(lang));
    }

    /** Імпорт з XLSX / CSV: порожній ID — нова людина, інакше зміни; dryRun — лише перевірка. */
    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImportResult importUsers(
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "dryRun", defaultValue = "true") boolean dryRun,
            @RequestParam(name = "lang", defaultValue = "uk") String lang) {
        return imports.importUsers(TableImport.read(file), lang, dryRun);
    }
}
