package com.jaxon.smart_gym.admin.internal.service;

import static com.jaxon.smart_gym.admin.internal.repository.AdminStore.*;

import java.sql.Statement;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import com.jaxon.smart_gym.media.internal.MediaAssetService;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.admin.internal.dto.request.CreateCatalogItemRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.CreateCatalogItemRequest.FoodNutrition;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminCatalogItemResponse;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.agent.internal.service.WorkoutCatalogLockService;
import com.jaxon.smart_gym.common.response.PageResponse;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AdminCatalogService {
    public enum Catalog {
        EXERCISES("exercise", "difficulty", Set.of("ACTIVE", "INACTIVE")),
        MUSCLES("muscle_group", "code", Set.of("ACTIVE", "INACTIVE")),
        EQUIPMENT("equipment", "category", Set.of("ACTIVE", "INACTIVE", "MAINTENANCE")),
        FOODS("food", "source", Set.of("ACTIVE", "INACTIVE"));

        final String table;
        final String detailColumn;
        final Set<String> statuses;

        Catalog(String table, String detailColumn, Set<String> statuses) {
            this.table = table;
            this.detailColumn = detailColumn;
            this.statuses = statuses;
        }

        void validate(String status) {
            if (!statuses.contains(status)) throw invalid("该目录不支持此状态");
        }
    }


    private static final Set<String> DIFFICULTIES = Set.of("BEGINNER", "INTERMEDIATE", "ADVANCED");
    private static final Set<String> EQUIPMENT_CATEGORIES = Set.of(
            "FREE_WEIGHT", "MACHINE", "CARDIO", "BODYWEIGHT", "ACCESSORY", "OTHER");
    private static final String FOOD_SOURCE = "ADMIN_MANUAL";
    private static final String FOOD_SOURCE_VERSION = "v1";

    private static final RowMapper<AdminCatalogItemResponse> ITEM = (rs, row) -> new AdminCatalogItemResponse(
            rs.getLong("id"), rs.getString("name"), rs.getString("detail"), rs.getString("status"),
            rs.getObject("cover_asset_id", Long.class), null, null, rs.getObject("agent_plan_eligible", Boolean.class));
    private final AdminStore store;
    private final JdbcTemplate jdbc;
    private final WorkoutCatalogLockService workoutLock;
    private final MediaAssetService media;

    @Transactional(readOnly = true)
    public PageResponse<AdminCatalogItemResponse> list(Catalog catalog, String keyword, String status, int page, int size) {
        var from = new StringBuilder("FROM ").append(catalog.table).append(" WHERE 1=1");
        var params = new MapSqlParameterSource();
        if (keyword != null && !keyword.isBlank()) {
            from.append(" AND INSTR(name,:keyword)>0");
            params.addValue("keyword", keyword.strip());
        }
        if (status != null && !status.isBlank()) {
            catalog.validate(status);
            from.append(" AND status=:status");
            params.addValue("status", status);
        }
        var result = store.page(fields(catalog), from.toString(), "id DESC", params, ITEM, page, size);
        var covers = media.covers(result.items().stream().map(AdminCatalogItemResponse::coverAssetId).filter(Objects::nonNull).toList());
        return PageResponse.of(result.items().stream().map(item -> {
            var cover = item.coverAssetId() == null ? MediaAssetService.Cover.EMPTY : covers.getOrDefault(item.coverAssetId(), MediaAssetService.Cover.EMPTY);
            return new AdminCatalogItemResponse(item.id(), item.name(), item.detail(), item.status(), item.coverAssetId(), cover.coverUrl(), cover.coverUrlExpiresAt(), item.agentPlanEligible());
        }).toList(), result.page(), result.pageSize(), result.total());
    }

    @Transactional(readOnly = true)
    public List<AllergenOption> allergens() {
        return jdbc.query("SELECT id, name FROM allergen ORDER BY id",
                (rs, row) -> new AllergenOption(rs.getLong("id"), rs.getString("name")));
    }

    public record AllergenOption(long id, String name) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminCatalogItemResponse create(long actor, Catalog catalog, CreateCatalogItemRequest input, String trace) {
        String name = input.name().strip();
        String description = input.description() == null || input.description().isBlank()
                ? null : input.description().strip();
        store.lockOperator(actor);
        if (catalog != Catalog.FOODS) workoutLock.lockForMaintenance();

        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM " + catalog.table + " WHERE name=?)", Boolean.class, name))) {
            throw conflict("CATALOG_ITEM_DUPLICATE", "该目录已存在同名条目");
        }

        long id;
        try {
            id = switch (catalog) {
                case EXERCISES -> insert("""
                        INSERT INTO exercise(name,difficulty,default_rest_seconds,description,status,agent_plan_eligible)
                        VALUES (?,?,?,?,'ACTIVE',0)
                        """, name, choice(input.difficulty(), DIFFICULTIES, "请选择有效的动作难度"),
                        input.defaultRestSeconds() == null ? 90 : input.defaultRestSeconds(), description);
                case MUSCLES -> insert("INSERT INTO muscle_group(name,code,status) VALUES (?,?,'ACTIVE')",
                        name, muscleCode(input.code()));
                case EQUIPMENT -> insert("INSERT INTO equipment(name,category,description,status) VALUES (?,?,?,'ACTIVE')",
                        name, choice(input.category(), EQUIPMENT_CATEGORIES, "请选择有效的器械类型"), description);
                case FOODS -> createFood(name, description, input.nutrition());
            };
        } catch (DuplicateKeyException duplicate) {
            throw conflict("CATALOG_ITEM_DUPLICATE", "该目录已存在相同编码的条目");
        }
        var item = jdbc.query("SELECT " + fields(catalog) + " FROM " + catalog.table + " WHERE id=?", ITEM, id)
                .stream().findFirst().orElseThrow(() -> new IllegalStateException("新增目录条目后无法读取记录"));
        store.audit(actor, "CREATE_CATALOG_ITEM", catalog.name(), Long.toString(id), trace,
                Map.of("name", item.name(), "detail", item.detail(), "status", item.status()));
        return item;
    }

    private long createFood(String name, String description, FoodNutrition nutrition) {
        if (nutrition == null) throw invalid("请填写每 100 克的营养数据和过敏原信息");
        var selected = new LinkedHashSet<>(nutrition.allergenIds());
        var known = jdbc.queryForList("SELECT id FROM allergen", Long.class);
        if (!known.containsAll(selected)) throw invalid("请选择有效的过敏原");

        long id = insert("INSERT INTO food(name,description,source,source_version,status) VALUES (?,?,?,?,'ACTIVE')",
                name, description, FOOD_SOURCE, FOOD_SOURCE_VERSION);
        jdbc.update("""
                INSERT INTO food_nutrition(food_id,serving_amount,serving_unit,calories,protein_g,carbohydrate_g,fat_g,source,source_version)
                VALUES (?,100,'g',?,?,?,?,?,?)
                """, id, nutrition.calories(), nutrition.proteinG(), nutrition.carbohydrateG(), nutrition.fatG(),
                FOOD_SOURCE, FOOD_SOURCE_VERSION);
        for (long allergenId : selected) {
            jdbc.update("INSERT INTO food_allergen(food_id,allergen_id,source) VALUES (?,?,?)",
                    id, allergenId, FOOD_SOURCE);
        }
        return id;
    }

    private long insert(String sql, Object... values) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        Number id = keys.getKey();
        if (id == null) throw new IllegalStateException("新增目录条目后未取得主键");
        return id.longValue();
    }

    private static String muscleCode(String value) {
        String code = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z][A-Z0-9_]{0,63}")) throw invalid("肌群编码须以字母开头，可包含字母、数字和下划线");
        return code;
    }

    private static String choice(String value, Set<String> allowed, String message) {
        if (value == null || !allowed.contains(value)) throw invalid(message);
        return value;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminCatalogItemResponse status(long actor, Catalog catalog, long id, String status, String reason, String trace) {
        catalog.validate(status);
        store.lockOperator(actor);
        if (catalog != Catalog.FOODS) workoutLock.lockForMaintenance();
        var item = jdbc.query("SELECT " + fields(catalog) + " FROM " + catalog.table + " WHERE id=? FOR UPDATE", ITEM, id)
                .stream().findFirst().orElseThrow(() -> missing("目录条目不存在"));
        if (status.equals(item.status())) {
            var cover = item.coverAssetId() == null ? MediaAssetService.Cover.EMPTY
                    : media.covers(List.of(item.coverAssetId())).getOrDefault(item.coverAssetId(), MediaAssetService.Cover.EMPTY);
            return new AdminCatalogItemResponse(id, item.name(), item.detail(), status, item.coverAssetId(), cover.coverUrl(), cover.coverUrlExpiresAt(), item.agentPlanEligible());
        }
        jdbc.update("UPDATE " + catalog.table + " SET status=? WHERE id=?", status, id);
        store.audit(actor, "UPDATE_CATALOG_STATUS", catalog.name(), Long.toString(id), trace,
                Map.of("before", item.status(), "after", status, "reason", reason.strip()));
        var cover = item.coverAssetId() == null ? MediaAssetService.Cover.EMPTY
                : media.covers(List.of(item.coverAssetId())).getOrDefault(item.coverAssetId(), MediaAssetService.Cover.EMPTY);
        return new AdminCatalogItemResponse(id, item.name(), item.detail(), status, item.coverAssetId(), cover.coverUrl(), cover.coverUrlExpiresAt(), item.agentPlanEligible());
    }

    private String fields(Catalog catalog) {
        return "id,name," + catalog.detailColumn + " AS detail,status,"
                + (catalog != Catalog.MUSCLES ? "cover_asset_id" : "NULL AS cover_asset_id")
                + "," + (catalog == Catalog.EXERCISES ? "agent_plan_eligible" : "NULL AS agent_plan_eligible");
    }
}
