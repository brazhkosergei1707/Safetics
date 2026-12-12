package com.safetics.items;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.assets.AttributeValidator;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.items.ItemDtos.LookupListRequest;
import com.safetics.items.ItemDtos.LookupListView;
import com.safetics.items.ItemDtos.LookupValueRequest;
import com.safetics.items.ItemDtos.LookupValueView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Довідники компанії з ієрархією (категорія ВНП → модель, епоха → тип артефакту) для поля типу «довідник».
 * Значення не видаляються — лише деактивуються: збережене деактивоване значення лишається дійсним.
 */
@Service
public class LookupService {

    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };

    private final JdbcClient db;
    private final JsonMapper json;
    private final AuditService audit;

    public LookupService(JdbcClient db, JsonMapper json, AuditService audit) {
        this.db = db;
        this.json = json;
        this.audit = audit;
    }

    public List<LookupListView> list() {
        Map<UUID, List<LookupValueView>> values = new HashMap<>();
        db.sql("select id, list_id, parent_id, code, label, sort_order, active from lookup_value order by sort_order, code")
                .query((rs, n) -> values.computeIfAbsent(rs.getObject("list_id", UUID.class), k -> new ArrayList<>())
                        .add(value(rs)))
                .list();
        return db.sql("select id, code, name, template_key from lookup_list order by code")
                .query((rs, n) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    return new LookupListView(id, rs.getString("code"), json.readValue(rs.getString("name"), NAME),
                            rs.getString("template_key"), values.getOrDefault(id, List.of()));
                })
                .list();
    }

    public LookupListView get(UUID id) {
        return list().stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow(ApiException::notFound);
    }

    public Optional<LookupListView> findByCode(String code) {
        return list().stream().filter(l -> l.code().equals(code)).findFirst();
    }

    public boolean exists(String code) {
        return db.sql("select exists (select 1 from lookup_list where code = ?)").param(code).query(Boolean.class).single();
    }

    @Transactional
    public LookupListView create(LookupListRequest request, String templateKey) {
        validateList(request);
        if (exists(request.code())) {
            throw ApiException.validation("code", "duplicate");
        }
        UUID id = db.sql("""
                        insert into lookup_list (company_id, code, name, template_key) values (?, ?, cast(? as jsonb), ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), request.code(), json.writeValueAsString(request.name()), templateKey)
                .query(UUID.class).single();
        audit.record("lookup_list", id, "create", Map.of("code", request.code()));
        return get(id);
    }

    @Transactional
    public LookupListView update(UUID id, LookupListRequest request) {
        LookupListView existing = get(id);
        if (!existing.code().equals(request.code())) {
            throw ApiException.validation("code", "immutable");
        }
        validateList(request);
        db.sql("update lookup_list set name = cast(? as jsonb), updated_at = now() where id = ?")
                .params(json.writeValueAsString(request.name()), id).update();
        audit.record("lookup_list", id, "update", Map.of("code", request.code()));
        return get(id);
    }

    /** Нове значення: батьківське — з цього ж списку. */
    @Transactional
    public LookupListView addValue(UUID listId, LookupValueRequest request) {
        LookupListView list = get(listId);
        validateValue(request);
        if (request.parentId() != null && list.values().stream().noneMatch(v -> v.id().equals(request.parentId()))) {
            throw ApiException.validation("parentId", "not_found");
        }
        if (list.values().stream().anyMatch(v -> v.code().equals(request.code()))) {
            throw ApiException.validation("code", "duplicate");
        }
        int sort = request.sortOrder() != null ? request.sortOrder()
                : list.values().stream().mapToInt(LookupValueView::sortOrder).max().orElse(0) + 10;
        db.sql("""
                        insert into lookup_value (company_id, list_id, parent_id, code, label, sort_order, active)
                        values (?, ?, ?, ?, cast(? as jsonb), ?, ?)
                        """)
                .params(TenantContext.requireCompanyId(), listId, request.parentId(), request.code(),
                        json.writeValueAsString(request.label()), sort, !Boolean.FALSE.equals(request.active()))
                .update();
        audit.record("lookup_list", listId, "value_add", Map.of("code", request.code()));
        return get(listId);
    }

    /** Зміна значення: назва, порядок, активність (код і батьківське не змінюються). */
    @Transactional
    public LookupListView updateValue(UUID valueId, LookupValueRequest request) {
        Object[] current = db.sql("select list_id, code, parent_id from lookup_value where id = ?").param(valueId)
                .query((rs, n) -> new Object[] {rs.getObject("list_id", UUID.class), rs.getString("code"),
                        rs.getObject("parent_id", UUID.class)})
                .optional().orElseThrow(ApiException::notFound);
        if (!current[1].equals(request.code())) {
            throw ApiException.validation("code", "immutable");
        }
        validateValue(request);
        db.sql("""
                        update lookup_value set label = cast(? as jsonb), sort_order = coalesce(?, sort_order),
                                                active = coalesce(?, active)
                        where id = ?
                        """)
                .params(json.writeValueAsString(request.label()), request.sortOrder(), request.active(), valueId).update();
        audit.record("lookup_list", (UUID) current[0], "value_update",
                Map.of("code", request.code(), "active", String.valueOf(request.active())));
        return get((UUID) current[0]);
    }

    /** Перевірка значень поля «довідник» для {@link AttributeValidator}. */
    public AttributeValidator.Lookups lookups() {
        Map<String, Optional<Boolean>> cache = new HashMap<>();
        return (listCode, valueId) -> cache.computeIfAbsent(listCode + "|" + valueId, k -> db.sql("""
                        select v.active from lookup_value v join lookup_list l on l.id = v.list_id
                        where l.code = ? and v.id = ?
                        """)
                .params(listCode, valueId).query(Boolean.class).optional());
    }

    /** Назви значень з батьківськими: id → «Категорія / Модель» мовою lang. */
    public Map<String, String> paths(String lang) {
        Map<UUID, Object[]> values = new LinkedHashMap<>();
        db.sql("select id, parent_id, label from lookup_value")
                .query((rs, n) -> values.put(rs.getObject("id", UUID.class), new Object[] {rs.getObject("parent_id", UUID.class),
                        label(json.readValue(rs.getString("label"), NAME), lang)}))
                .list();
        Map<String, String> result = new HashMap<>();
        for (Map.Entry<UUID, Object[]> entry : values.entrySet()) {
            StringBuilder path = new StringBuilder((String) entry.getValue()[1]);
            UUID parent = (UUID) entry.getValue()[0];
            for (int depth = 0; parent != null && depth < 10; depth++) {
                Object[] p = values.get(parent);
                if (p == null) {
                    break;
                }
                path.insert(0, p[1] + " / ");
                parent = (UUID) p[0];
            }
            result.put(entry.getKey().toString(), path.toString());
        }
        return result;
    }

    static String label(Map<String, String> label, String lang) {
        if (label == null || label.isEmpty()) {
            return "";
        }
        String value = label.get(lang);
        if (value == null || value.isBlank()) {
            value = label.get("en");
        }
        if (value == null || value.isBlank()) {
            value = label.values().stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse("");
        }
        return value;
    }

    private static void validateList(LookupListRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (!request.code().matches("[a-z][a-z0-9_]{1,49}")) {
            errors.put("code", "invalid_format");
        }
        if (request.name().isEmpty() || request.name().values().stream().allMatch(v -> v == null || v.isBlank())) {
            errors.put("name", "required");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private static void validateValue(LookupValueRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (!request.code().matches("[a-z0-9][a-z0-9_.-]{0,49}")) {
            errors.put("code", "invalid_format");
        }
        if (request.label().isEmpty() || request.label().values().stream().allMatch(v -> v == null || v.isBlank())) {
            errors.put("label", "required");
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private LookupValueView value(ResultSet rs) throws SQLException {
        return new LookupValueView(rs.getObject("id", UUID.class), rs.getObject("parent_id", UUID.class),
                rs.getString("code"), json.readValue(rs.getString("label"), NAME), rs.getInt("sort_order"),
                rs.getBoolean("active"));
    }
}
