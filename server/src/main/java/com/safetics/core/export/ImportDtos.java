package com.safetics.core.export;

import java.util.List;
import java.util.Map;

import jakarta.validation.constraints.NotNull;

import io.swagger.v3.oas.annotations.media.Schema;

/** Результат імпорту з Excel / CSV: перевірка (dryRun) і запис — той самий формат. */
public final class ImportDtos {

    private ImportDtos() {
    }

    /**
     * row — номер рядка у файлі (заголовок — 1); key — що це за рядок (код позиції, назва послуги); errors —
     * колонка → код помилки; detail — значення, яке не розпізнано (невідомий код операції тощо).
     */
    public record ImportRow(
            @NotNull int row,
            String key,
            @NotNull @Schema(allowableValues = {"create", "update", "unchanged", "error"}) String action,
            @NotNull Map<String, String> errors,
            String detail) {
    }

    /** applied — записано (false — лише перевірка). */
    public record ImportResult(
            @NotNull List<ImportRow> rows,
            @NotNull int created,
            @NotNull int updated,
            @NotNull int unchanged,
            @NotNull int failed,
            @NotNull boolean applied) {
    }
}
