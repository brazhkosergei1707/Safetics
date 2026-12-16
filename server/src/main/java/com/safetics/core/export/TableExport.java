package com.safetics.core.export;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Табличний експорт без сторонніх бібліотек: CSV (UTF-8 з BOM, «;» — відкривається в Excel) і мінімальний
 * XLSX (один аркуш, рядки — inline-рядки, числа — числа). Комірка — String або BigDecimal.
 */
public final class TableExport {

    public static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    public static final String CSV = "text/csv; charset=utf-8";

    /** Файл для завантаження. */
    public record File(String name, String contentType, byte[] content) {
    }

    /** Заголовок і рядки; рядок — значення в порядку колонок. */
    public record Table(List<String> header, List<List<Object>> rows) {
    }

    private TableExport() {
    }

    /** format: xlsx або csv (інше — csv); baseName — без розширення. */
    public static File file(Table table, String format, String baseName, String sheetName) {
        return "xlsx".equals(format)
                ? new File(baseName + ".xlsx", XLSX, xlsx(table, sheetName))
                : new File(baseName + ".csv", CSV, csv(table));
    }

    public static byte[] csv(Table table) {
        StringBuilder out = new StringBuilder("﻿");
        appendCsv(out, new ArrayList<>(table.header()));
        for (List<Object> row : table.rows()) {
            appendCsv(out, row);
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendCsv(StringBuilder out, List<?> row) {
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) {
                out.append(';');
            }
            Object cell = row.get(i);
            String text = cell instanceof BigDecimal d ? d.toPlainString() : String.valueOf(cell);
            out.append('"').append(text.replace("\"", "\"\"")).append('"');
        }
        out.append("\r\n");
    }

    /** Мінімальний XLSX: один аркуш, рядки — inline-рядки, числа — числа. */
    public static byte[] xlsx(Table table, String sheetName) {
        return xlsx(table, sheetName, List.of());
    }

    /**
     * Випадаючий список у колонці шаблону: значення — на прихованому аркуші «Lists», перевірка даних Excel не
     * дає ввести інше (вставлене копіюванням усе одно перевіряє сервер).
     */
    public record Validation(int column, List<String> values) {
    }

    /** Рядків шаблону з перевіркою даних (після заголовка). */
    private static final int TEMPLATE_ROWS = 5000;

    /** XLSX з випадаючими списками (validations) — для шаблонів імпорту. */
    public static byte[] xlsx(Table table, String sheetName, List<Validation> validations) {
        List<Validation> lists = validations.stream().filter(v -> !v.values().isEmpty()).toList();
        boolean withLists = !lists.isEmpty();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="xml" ContentType="application/xml"/>
                    <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                    <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    %s</Types>""".formatted(withLists
                    ? "<Override PartName=\"/xl/worksheets/sheet2.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>\n"
                    : ""));
            entry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                    </Relationships>""");
            entry(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <sheets><sheet name="%s" sheetId="1" r:id="rId1"/>%s</sheets>
                    </workbook>""".formatted(escape(sheetName.length() > 31 ? sheetName.substring(0, 31) : sheetName),
                    withLists ? "<sheet name=\"Lists\" sheetId=\"2\" state=\"hidden\" r:id=\"rId2\"/>" : ""));
            entry(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                    %s</Relationships>""".formatted(withLists
                    ? "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet2.xml\"/>\n"
                    : ""));
            StringBuilder sheet = new StringBuilder("""
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""");
            if (withLists) {
                // Шаблон: ширші колонки, щоб заголовки й значення списків було видно
                sheet.append("<cols><col min=\"1\" max=\"").append(Math.max(1, table.header().size()))
                        .append("\" width=\"24\" customWidth=\"1\"/></cols>");
            }
            sheet.append("<sheetData>");
            List<List<Object>> all = new ArrayList<>();
            all.add(new ArrayList<>(table.header()));
            all.addAll(table.rows());
            appendRows(sheet, all);
            sheet.append("</sheetData>");
            if (withLists) {
                sheet.append("<dataValidations count=\"").append(lists.size()).append("\">");
                for (int i = 0; i < lists.size(); i++) {
                    Validation v = lists.get(i);
                    String col = column(v.column());
                    String listCol = column(i);
                    sheet.append("<dataValidation type=\"list\" allowBlank=\"1\" showErrorMessage=\"1\" sqref=\"")
                            .append(col).append(2).append(':').append(col).append(TEMPLATE_ROWS + 1).append("\"><formula1>Lists!$")
                            .append(listCol).append("$1:$").append(listCol).append('$').append(v.values().size())
                            .append("</formula1></dataValidation>");
                }
                sheet.append("</dataValidations>");
            }
            sheet.append("</worksheet>");
            entry(zip, "xl/worksheets/sheet1.xml", sheet.toString());
            if (withLists) {
                int longest = lists.stream().mapToInt(v -> v.values().size()).max().orElse(0);
                List<List<Object>> columns = new ArrayList<>();
                for (int r = 0; r < longest; r++) {
                    List<Object> row = new ArrayList<>();
                    for (Validation v : lists) {
                        row.add(r < v.values().size() ? v.values().get(r) : "");
                    }
                    columns.add(row);
                }
                StringBuilder hidden = new StringBuilder("""
                        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                        <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""");
                appendRows(hidden, columns);
                hidden.append("</sheetData></worksheet>");
                entry(zip, "xl/worksheets/sheet2.xml", hidden.toString());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot build xlsx", e);
        }
        return bytes.toByteArray();
    }

    private static void appendRows(StringBuilder sheet, List<List<Object>> rows) {
        for (int r = 0; r < rows.size(); r++) {
            sheet.append("<row r=\"").append(r + 1).append("\">");
            List<Object> row = rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                String ref = column(c) + (r + 1);
                Object cell = row.get(c);
                if (cell instanceof BigDecimal number) {
                    sheet.append("<c r=\"").append(ref).append("\"><v>").append(number.toPlainString()).append("</v></c>");
                } else if (cell != null && !String.valueOf(cell).isEmpty()) {
                    sheet.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                            .append(escape(String.valueOf(cell))).append("</t></is></c>");
                }
            }
            sheet.append("</row>");
        }
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    static String column(int index) {
        StringBuilder name = new StringBuilder();
        int n = index + 1;
        while (n > 0) {
            int rem = (n - 1) % 26;
            name.insert(0, (char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return name.toString();
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (char ch : text.toCharArray()) {
            switch (ch) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                default -> {
                    // Керувальні символи XML не дозволяє
                    if (ch >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') {
                        out.append(ch);
                    }
                }
            }
        }
        return out.toString();
    }
}
