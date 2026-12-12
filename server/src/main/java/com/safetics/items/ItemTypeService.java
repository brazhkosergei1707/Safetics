package com.safetics.items;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.safetics.assets.AssetTypeService;
import com.safetics.assets.FieldDefinition;
import com.safetics.assets.StatusDefinition;
import com.safetics.core.audit.AuditService;
import com.safetics.core.tenancy.TenantContext;
import com.safetics.core.web.ApiException;
import com.safetics.items.ItemDtos.ItemTypeRequest;
import com.safetics.items.ItemDtos.ItemTypeView;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Типи елементів (знахідка ВНП, зразок керна): поля, статуси в порядку, префікс номера, прапорці. Налаштовує
 * адмін (catalog.manage), як типи обладнання; галузевий шаблон дає готові.
 */
@Service
public class ItemTypeService {

    private static final TypeReference<Map<String, String>> NAME = new TypeReference<>() {
    };
    private static final TypeReference<List<FieldDefinition>> FIELDS = new TypeReference<>() {
    };
    private static final TypeReference<List<StatusDefinition>> STATUSES = new TypeReference<>() {
    };
    private static final String SELECT = """
            select id, code, name, number_prefix, fields, statuses, requires_coordinates, requires_photo, client_visible,
                   sort_order, template_key, archived_at
            from item_type
            """;

    private final JdbcClient db;
    private final JsonMapper json;
    private final LookupService lookups;
    private final AuditService audit;

    public ItemTypeService(JdbcClient db, JsonMapper json, LookupService lookups, AuditService audit) {
        this.db = db;
        this.json = json;
        this.lookups = lookups;
        this.audit = audit;
    }

    public List<ItemTypeView> list(boolean includeArchived) {
        return db.sql(SELECT + (includeArchived ? "" : " where archived_at is null") + " order by sort_order, code")
                .query(this::map).list();
    }

    public ItemTypeView get(UUID id) {
        return find(id).orElseThrow(ApiException::notFound);
    }

    public Optional<ItemTypeView> find(UUID id) {
        return db.sql(SELECT + " where id = ?").param(id).query(this::map).optional();
    }

    public Optional<ItemTypeView> findByCode(String code) {
        return db.sql(SELECT + " where code = ?").param(code).query(this::map).optional();
    }

    @Transactional
    public ItemTypeView create(ItemTypeRequest request, String templateKey) {
        validate(request);
        if (findByCode(request.code()).isPresent()) {
            throw ApiException.validation("code", "duplicate");
        }
        UUID id = db.sql("""
                        insert into item_type (company_id, code, name, number_prefix, fields, statuses, requires_coordinates,
                                               requires_photo, client_visible, sort_order, template_key)
                        values (?, ?, cast(? as jsonb), ?, cast(? as jsonb), cast(? as jsonb), ?, ?, ?,
                                coalesce(?, (select coalesce(max(sort_order), 0) + 10 from item_type)), ?)
                        returning id
                        """)
                .params(TenantContext.requireCompanyId(), request.code(), json.writeValueAsString(request.name()),
                        request.numberPrefix(), json.writeValueAsString(request.fields()),
                        json.writeValueAsString(request.statuses()), Boolean.TRUE.equals(request.requiresCoordinates()),
                        Boolean.TRUE.equals(request.requiresPhoto()), Boolean.TRUE.equals(request.clientVisible()),
                        request.sortOrder(), templateKey)
                .query(UUID.class).single();
        audit.record("item_type", id, "create", Map.of("code", request.code()));
        return get(id);
    }

    @Transactional
    public ItemTypeView update(UUID id, ItemTypeRequest request) {
        ItemTypeView existing = get(id);
        if (!existing.code().equals(request.code())) {
            throw ApiException.validation("code", "immutable");
        }
        validate(request);
        // Статус, що вже є в елементах, прибрати не можна
        Set<String> kept = request.statuses().stream().map(StatusDefinition::code).collect(Collectors.toSet());
        List<String> used = db.sql("select distinct status from item where type_id = ?").param(id).query(String.class).list();
        for (String status : used) {
            if (!kept.contains(status)) {
                throw ApiException.validation("statuses", "status_in_use");
            }
        }
        db.sql("""
                        update item_type set name = cast(? as jsonb), number_prefix = ?, fields = cast(? as jsonb),
                                             statuses = cast(? as jsonb), requires_coordinates = ?, requires_photo = ?,
                                             client_visible = ?, sort_order = coalesce(?, sort_order), updated_at = now()
                        where id = ?
                        """)
                .params(json.writeValueAsString(request.name()), request.numberPrefix(),
                        json.writeValueAsString(request.fields()), json.writeValueAsString(request.statuses()),
                        Boolean.TRUE.equals(request.requiresCoordinates()), Boolean.TRUE.equals(request.requiresPhoto()),
                        Boolean.TRUE.equals(request.clientVisible()), request.sortOrder(), id)
                .update();
        audit.record("item_type", id, "update", Map.of("code", request.code()));
        return get(id);
    }

    public ItemTypeView setArchived(UUID id, boolean archived) {
        ItemTypeView existing = get(id);
        if (existing.archived() == archived) {
            return existing;
        }
        db.sql("update item_type set archived_at = " + (archived ? "now()" : "null") + ", updated_at = now() where id = ?")
                .param(id).update();
        audit.record("item_type", id, archived ? "archive" : "restore", Map.of("code", existing.code()));
        return get(id);
    }

    private void validate(ItemTypeRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (!request.code().matches("[a-z][a-z0-9_]{1,49}")) {
            errors.put("code", "invalid_format");
        }
        if (request.name().isEmpty() || request.name().values().stream().allMatch(v -> v == null || v.isBlank())) {
            errors.put("name", "required");
        }
        if (!request.numberPrefix().matches("[A-Z0-9]{1,5}")) {
            errors.put("numberPrefix", "invalid_format");
        }
        AssetTypeService.validateFields(request.fields(), errors, "fields", true);
        for (int i = 0; i < request.fields().size(); i++) {
            FieldDefinition field = request.fields().get(i);
            if (FieldDefinition.LOOKUP.equals(field.type()) && field.lookup() != null && !field.lookup().isBlank()
                    && !lookups.exists(field.lookup())) {
                errors.put("fields[" + i + "].lookup", "not_found");
            }
        }
        if (request.statuses().isEmpty()) {
            errors.put("statuses", "required");
        }
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < request.statuses().size(); i++) {
            StatusDefinition status = request.statuses().get(i);
            if (status.code() == null || !status.code().matches("[a-z][a-z0-9_]{0,49}")) {
                errors.put("statuses[" + i + "].code", "invalid_format");
            } else if (!codes.add(status.code())) {
                errors.put("statuses[" + i + "].code", "duplicate");
            }
            if (status.label() == null || status.label().values().stream().allMatch(v -> v == null || v.isBlank())) {
                errors.put("statuses[" + i + "].label", "required");
            }
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private ItemTypeView map(ResultSet rs, int rowNum) throws SQLException {
        return new ItemTypeView(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                json.readValue(rs.getString("name"), NAME),
                rs.getString("number_prefix"),
                json.readValue(rs.getString("fields"), FIELDS),
                json.readValue(rs.getString("statuses"), STATUSES),
                rs.getBoolean("requires_coordinates"),
                rs.getBoolean("requires_photo"),
                rs.getBoolean("client_visible"),
                rs.getInt("sort_order"),
                rs.getString("template_key"),
                rs.getObject("archived_at") != null);
    }
}
