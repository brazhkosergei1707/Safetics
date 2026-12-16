package com.safetics.core.export;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.safetics.core.web.ApiException;

/**
 * Читання таблиці для імпорту без сторонніх бібліотек: XLSX (перший аркуш; рядки зі спільних рядків, inline і
 * чисел) або CSV (UTF-8, «;» або «,», лапки). Результат — рядки клітинок-текстів; перший рядок — заголовки.
 * Обмеження: файл до 2 МБ, розпакований XLSX до 30 МБ, до 5000 рядків даних.
 */
public final class TableImport {

    public static final int MAX_ROWS = 5000;
    private static final long MAX_UNZIPPED = 30L * 1024 * 1024;

    /** Таблиця: заголовки й рядки даних (номер рядка у файлі — index + 2). */
    public record Sheet(List<String> header, List<List<String>> rows) {

        /** Індекс колонки за заголовком (без регістру й пробілів по краях); -1 — немає. */
        public int column(String... names) {
            for (String name : names) {
                for (int i = 0; i < header.size(); i++) {
                    if (header.get(i).trim().equalsIgnoreCase(name.trim())) {
                        return i;
                    }
                }
            }
            return -1;
        }

        public static String cell(List<String> row, int column) {
            if (column < 0 || column >= row.size() || row.get(column) == null) {
                return "";
            }
            return row.get(column).trim();
        }
    }

    private TableImport() {
    }

    /** Завантажений файл (до 2 МБ). */
    public static Sheet read(org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.validation("file", "required");
        }
        if (file.getSize() > 2L * 1024 * 1024) {
            throw ApiException.validation("file", "too_large");
        }
        try {
            return read(file.getBytes(), file.getOriginalFilename());
        } catch (IOException e) {
            throw ApiException.validation("file", "invalid_format");
        }
    }

    /** Файл для завантаження у відповіді (шаблон). */
    public static org.springframework.http.ResponseEntity<byte[]> download(TableExport.File file) {
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        org.springframework.http.ContentDisposition.attachment().filename(file.name(), StandardCharsets.UTF_8)
                                .build().toString())
                .contentType(org.springframework.http.MediaType.parseMediaType(file.contentType()))
                .body(file.content());
    }

    /** filename — для визначення формату (.xlsx або .csv); помилка формату — 400 file: invalid_format. */
    public static Sheet read(byte[] content, String filename) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        List<List<String>> all;
        try {
            all = name.endsWith(".csv") || (!name.endsWith(".xlsx") && !isZip(content)) ? csv(content) : xlsx(content);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw ApiException.validation("file", "invalid_format");
        }
        // Порожні рядки в кінці й посередині не рахуються
        List<List<String>> rows = new ArrayList<>();
        for (List<String> row : all) {
            if (row.stream().anyMatch(c -> c != null && !c.isBlank())) {
                rows.add(row);
            }
        }
        if (rows.isEmpty()) {
            throw ApiException.validation("file", "empty");
        }
        if (rows.size() - 1 > MAX_ROWS) {
            throw ApiException.validation("file", "too_many_rows");
        }
        return new Sheet(rows.getFirst().stream().map(h -> h == null ? "" : h.trim()).toList(), rows.subList(1, rows.size()));
    }

    private static boolean isZip(byte[] content) {
        return content.length > 4 && content[0] == 'P' && content[1] == 'K';
    }

    // ---------------------------------------------------------------- CSV

    static List<List<String>> csv(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        int firstLine = text.indexOf('\n') < 0 ? text.length() : text.indexOf('\n');
        String head = text.substring(0, firstLine);
        char delimiter = head.chars().filter(c -> c == ';').count() >= head.chars().filter(c -> c == ',').count() ? ';' : ',';
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == delimiter) {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(ch);
            }
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    // ---------------------------------------------------------------- XLSX

    static List<List<String>> xlsx(byte[] content) throws Exception {
        Map<String, byte[]> files = unzip(content);
        List<String> shared = new ArrayList<>();
        if (files.containsKey("xl/sharedStrings.xml")) {
            NodeList items = parse(files.get("xl/sharedStrings.xml")).getElementsByTagNameNS("*", "si");
            for (int i = 0; i < items.getLength(); i++) {
                shared.add(text((Element) items.item(i)));
            }
        }
        String sheetPath = firstSheet(files);
        byte[] sheet = files.get(sheetPath);
        if (sheet == null) {
            throw ApiException.validation("file", "invalid_format");
        }
        List<List<String>> rows = new ArrayList<>();
        NodeList rowNodes = parse(sheet).getElementsByTagNameNS("*", "row");
        for (int r = 0; r < rowNodes.getLength(); r++) {
            Element rowEl = (Element) rowNodes.item(r);
            int rowNumber = rowEl.hasAttribute("r") ? Integer.parseInt(rowEl.getAttribute("r")) : rows.size() + 1;
            while (rows.size() < rowNumber - 1) {
                rows.add(new ArrayList<>());
            }
            if (rows.size() > MAX_ROWS + 1) {
                throw ApiException.validation("file", "too_many_rows");
            }
            List<String> row = new ArrayList<>();
            NodeList cells = rowEl.getElementsByTagNameNS("*", "c");
            for (int c = 0; c < cells.getLength(); c++) {
                Element cellEl = (Element) cells.item(c);
                int index = cellEl.hasAttribute("r") ? columnIndex(cellEl.getAttribute("r")) : row.size();
                while (row.size() < index) {
                    row.add("");
                }
                row.add(value(cellEl, shared));
            }
            rows.add(row);
        }
        return rows;
    }

    private static String value(Element cell, List<String> shared) {
        String type = cell.getAttribute("t");
        if ("inlineStr".equals(type)) {
            NodeList is = cell.getElementsByTagNameNS("*", "is");
            return is.getLength() == 0 ? "" : text((Element) is.item(0));
        }
        NodeList v = cell.getElementsByTagNameNS("*", "v");
        String raw = v.getLength() == 0 ? "" : v.item(0).getTextContent();
        if ("s".equals(type)) {
            int index = Integer.parseInt(raw.trim());
            return index < shared.size() ? shared.get(index) : "";
        }
        if ("b".equals(type)) {
            return "1".equals(raw.trim()) ? "TRUE" : "FALSE";
        }
        return raw;
    }

    /** Текст елемента: усі <t> (rich text — кілька частин), без фонетичних підказок <rPh>. */
    private static String text(Element element) {
        StringBuilder out = new StringBuilder();
        NodeList parts = element.getElementsByTagNameNS("*", "t");
        for (int i = 0; i < parts.getLength(); i++) {
            Node parent = parts.item(i).getParentNode();
            if (parent != null && "rPh".equals(parent.getLocalName())) {
                continue;
            }
            out.append(parts.item(i).getTextContent());
        }
        return out.toString();
    }

    /** Перший аркуш книги — за workbook.xml і його зв'язками; інакше sheet1.xml. */
    private static String firstSheet(Map<String, byte[]> files) throws Exception {
        byte[] workbook = files.get("xl/workbook.xml");
        byte[] rels = files.get("xl/_rels/workbook.xml.rels");
        if (workbook != null && rels != null) {
            NodeList sheets = parse(workbook).getElementsByTagNameNS("*", "sheet");
            if (sheets.getLength() > 0) {
                Element first = (Element) sheets.item(0);
                String rid = first.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
                NodeList relations = parse(rels).getElementsByTagNameNS("*", "Relationship");
                for (int i = 0; i < relations.getLength(); i++) {
                    Element rel = (Element) relations.item(i);
                    if (rel.getAttribute("Id").equals(rid)) {
                        String target = rel.getAttribute("Target");
                        return target.startsWith("/") ? target.substring(1) : "xl/" + target;
                    }
                }
            }
        }
        return "xl/worksheets/sheet1.xml";
    }

    private static Map<String, byte[]> unzip(byte[] content) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                boolean needed = name.equals("xl/workbook.xml") || name.equals("xl/_rels/workbook.xml.rels")
                        || name.equals("xl/sharedStrings.xml") || name.startsWith("xl/worksheets/");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int read;
                while ((read = zip.read(buffer)) > 0) {
                    total += read;
                    if (total > MAX_UNZIPPED) {
                        throw ApiException.validation("file", "too_large");
                    }
                    if (needed) {
                        out.write(buffer, 0, read);
                    }
                }
                if (needed) {
                    files.put(name, out.toByteArray());
                }
            }
        }
        return files;
    }

    private static Document parse(byte[] xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // Без DTD і зовнішніх сутностей (XXE)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        try (InputStream in = new ByteArrayInputStream(xml)) {
            return builder.parse(in);
        }
    }

    /** «AB12» → 27 (з нуля). */
    static int columnIndex(String ref) {
        int index = 0;
        for (char ch : ref.toCharArray()) {
            if (ch < 'A' || ch > 'Z') {
                break;
            }
            index = index * 26 + (ch - 'A' + 1);
        }
        return index - 1;
    }
}
