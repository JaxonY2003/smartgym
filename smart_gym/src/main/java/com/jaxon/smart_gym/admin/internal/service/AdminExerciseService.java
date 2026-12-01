package com.jaxon.smart_gym.admin.internal.service;

import static com.jaxon.smart_gym.admin.internal.repository.AdminStore.*;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.admin.internal.dto.request.ReviewExerciseRequest;
import com.jaxon.smart_gym.admin.internal.dto.request.SaveExerciseRequest;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminExerciseResponse;
import com.jaxon.smart_gym.admin.internal.dto.response.AdminExerciseResponse.ReviewIssue;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.agent.internal.service.WorkoutCatalogLockService;
import com.jaxon.smart_gym.agent.internal.service.WorkoutExerciseEligibilityEvaluator;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.training.internal.entity.*;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** 维护目录资料与审核资格；用户器械、经验及偏好仍由 Agent 候选加载器逐次检查。 */
@Service
@RequiredArgsConstructor
public class AdminExerciseService {
    private final JdbcTemplate jdbc;
    private final AdminStore store;
    private final WorkoutCatalogLockService workoutLock;
    private final WorkoutExerciseEligibilityEvaluator evaluator;
    private final JsonMapper json;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AdminExerciseResponse detail(long id) {
        return response(load(id, false));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminExerciseResponse create(long actor, SaveExerciseRequest input, String trace) {
        lock(actor);
        checkName(input.name(), 0);
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO exercise(name,english_name,description,difficulty,default_rest_seconds,
                        instructions,contraindications_json,status,agent_plan_eligible)
                    VALUES (?,?,?,?,?,?,?,'ACTIVE',0)
                    """, Statement.RETURN_GENERATED_KEYS);
            Object[] values = values(input);
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            return statement;
        }, keys);
        if (keys.getKey() == null) throw new IllegalStateException("新增动作后未取得主键");
        long id = keys.getKey().longValue();
        replaceLinks(id, input);
        store.audit(actor, "CREATE_CATALOG_ITEM", "EXERCISES", Long.toString(id), trace,
                Map.of("name", input.name().strip(), "agentPlanEligible", false));
        return response(load(id, false));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminExerciseResponse update(long actor, long id, SaveExerciseRequest input, String trace) {
        lock(actor);
        Exercise before = load(id, true);
        checkName(input.name(), id);
        Object[] fields = values(input);
        Object[] parameters = java.util.Arrays.copyOf(fields, fields.length + 1);
        parameters[fields.length] = id;
        // 审核绑定于这份完整资料；资料保存后必须重新审核，避免沿用旧版本资格。
        jdbc.update("""
                UPDATE exercise SET name=?,english_name=?,description=?,difficulty=?,default_rest_seconds=?,
                    instructions=?,contraindications_json=?,agent_plan_eligible=0 WHERE id=?
                """, parameters);
        replaceLinks(id, input);
        store.audit(actor, "UPDATE_EXERCISE_DEFINITION", "EXERCISES", Long.toString(id), trace,
                Map.of("name", input.name().strip(), "beforeEligible", Boolean.TRUE.equals(before.getAgentPlanEligible()),
                        "afterEligible", false));
        return response(load(id, false));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AdminExerciseResponse review(long actor, long id, ReviewExerciseRequest input, String trace) {
        lock(actor);
        Exercise exercise = load(id, true);
        AdminExerciseResponse current = response(exercise);
        if (input.eligible() && !current.reviewReady()) {
            String reasons = current.reviewIssues().stream().map(ReviewIssue::message).collect(Collectors.joining("；"));
            throw new BusinessException("EXERCISE_REVIEW_NOT_READY", "动作尚不能通过审核：" + reasons,
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
        if (current.agentPlanEligible() == input.eligible()) return current;
        jdbc.update("UPDATE exercise SET agent_plan_eligible=? WHERE id=?", input.eligible(), id);
        store.audit(actor, "REVIEW_EXERCISE_AGENT_ELIGIBILITY", "EXERCISES", Long.toString(id), trace,
                Map.of("before", current.agentPlanEligible(), "after", input.eligible(), "reason", input.reason().strip()));
        return response(load(id, false));
    }

    private void lock(long actor) {
        store.lockOperator(actor);
        workoutLock.lockForMaintenance();
    }

    private void checkName(String name, long id) {
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM exercise WHERE name=? AND id<>?)", Boolean.class, name.strip(), id))) {
            throw conflict("CATALOG_ITEM_DUPLICATE", "该目录已存在同名条目");
        }
    }

    private Object[] values(SaveExerciseRequest input) {
        return new Object[] {input.name().strip(), text(input.englishName()), text(input.description()), input.difficulty(),
                input.defaultRestSeconds() == null ? 90 : input.defaultRestSeconds(), text(input.instructions()),
                input.contraindications() == null ? null
                        : json.writeValueAsString(input.contraindications().stream().map(String::strip).distinct().toList())};
    }

    private static String text(String input) {
        return input == null || input.isBlank() ? null : input.strip();
    }

    private void replaceLinks(long id, SaveExerciseRequest input) {
        // 所有关系与主记录同事务替换；非法引用或重复关系使整个保存回滚。
        jdbc.update("DELETE FROM exercise_muscle WHERE exercise_id=?", id);
        Set<Long> muscleIds = new HashSet<>();
        for (var muscle : input.muscles() == null ? List.<SaveExerciseRequest.MuscleLink>of() : input.muscles()) {
            if (!muscleIds.add(muscle.muscleGroupId())) throw invalid("同一肌群不能重复关联");
            if (!exists("muscle_group", muscle.muscleGroupId())) throw invalid("关联的肌群不存在");
            jdbc.update("INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role) VALUES (?,?,?)",
                    id, muscle.muscleGroupId(), muscle.muscleRole());
        }
        jdbc.update("DELETE FROM exercise_equipment WHERE exercise_id=?", id);
        Set<Long> equipmentIds = new HashSet<>();
        for (var item : input.equipment() == null ? List.<SaveExerciseRequest.EquipmentLink>of() : input.equipment()) {
            if (!equipmentIds.add(item.equipmentId())) throw invalid("同一器械不能重复关联");
            if (!exists("equipment", item.equipmentId())) throw invalid("关联的器械不存在");
            jdbc.update("""
                    INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity) VALUES (?,?,?,?)
                    """, id, item.equipmentId(), item.required(), item.requiredQuantity());
        }
    }

    private boolean exists(String table, long id) {
        // table 只取上面的两个服务端常量，用户输入仅作为绑定值。
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM " + table + " WHERE id=?)", Boolean.class, id));
    }

    private Exercise load(long id, boolean forUpdate) {
        return jdbc.query("SELECT * FROM exercise WHERE id=?" + (forUpdate ? " FOR UPDATE" : ""), (rs, row) -> {
            Exercise exercise = new Exercise();
            exercise.setId(rs.getLong("id"));
            exercise.setName(rs.getString("name"));
            exercise.setEnglishName(rs.getString("english_name"));
            exercise.setDescription(rs.getString("description"));
            exercise.setDifficulty(rs.getString("difficulty"));
            exercise.setDefaultRestSeconds(rs.getObject("default_rest_seconds", Integer.class));
            exercise.setInstructions(rs.getString("instructions"));
            exercise.setContraindicationsJson(rs.getString("contraindications_json"));
            exercise.setStatus(rs.getString("status"));
            exercise.setAgentPlanEligible(rs.getBoolean("agent_plan_eligible"));
            return exercise;
        }, id).stream().findFirst().orElseThrow(() -> missing("动作不存在"));
    }

    private AdminExerciseResponse response(Exercise exercise) {
        long id = exercise.getId();
        var muscleRows = jdbc.query("""
                SELECT em.muscle_group_id,em.muscle_role,m.name,m.status,m.sort_order
                FROM exercise_muscle em LEFT JOIN muscle_group m ON m.id=em.muscle_group_id
                WHERE em.exercise_id=? ORDER BY em.id
                """, (rs, row) -> {
            var link = new ExerciseMuscle();
            link.setMuscleGroupId(rs.getLong("muscle_group_id"));
            link.setMuscleRole(rs.getString("muscle_role"));
            var muscle = new MuscleGroup();
            muscle.setId(link.getMuscleGroupId());
            muscle.setName(rs.getString("name"));
            muscle.setStatus(rs.getString("status"));
            muscle.setSortOrder(rs.getObject("sort_order", Integer.class));
            return new MuscleRow(link, muscle);
        }, id);
        var equipmentRows = jdbc.query("""
                SELECT ee.equipment_id,ee.required,ee.required_quantity,q.name,q.category,q.status
                FROM exercise_equipment ee LEFT JOIN equipment q ON q.id=ee.equipment_id
                WHERE ee.exercise_id=? ORDER BY ee.id
                """, (rs, row) -> {
            var link = new ExerciseEquipment();
            link.setEquipmentId(rs.getLong("equipment_id"));
            link.setRequired(rs.getObject("required", Boolean.class));
            link.setRequiredQuantity(rs.getObject("required_quantity", Integer.class));
            var item = new Equipment();
            item.setId(link.getEquipmentId());
            item.setName(rs.getString("name"));
            item.setCategory(rs.getString("category"));
            item.setStatus(rs.getString("status"));
            return new EquipmentRow(link, item);
        }, id);
        boolean approved = Boolean.TRUE.equals(exercise.getAgentPlanEligible());
        // 这里只检查目录资料是否可审核。使用最高经验与充足的虚拟库存，避免掺入某个用户的条件。
        exercise.setAgentPlanEligible(true);
        var evaluation = evaluator.evaluate(exercise, 3, false,
                equipmentRows.stream().collect(Collectors.toMap(r -> r.item().getId(), r -> Integer.MAX_VALUE)),
                equipmentRows.stream().map(EquipmentRow::link).toList(),
                equipmentRows.stream().map(EquipmentRow::item).collect(Collectors.toMap(Equipment::getId, Function.identity())),
                muscleRows.stream().filter(r -> "PRIMARY".equals(r.link().getMuscleRole())).map(MuscleRow::link).toList(),
                muscleRows.stream().map(MuscleRow::muscle).collect(Collectors.toMap(MuscleGroup::getId, Function.identity())));
        exercise.setAgentPlanEligible(approved);
        var issues = new ArrayList<ReviewIssue>();
        if (!evaluation.eligible()) issues.add(new ReviewIssue(evaluation.rejection().reasonCode(), evaluation.rejection().reason()));
        if (text(exercise.getInstructions()) == null) issues.add(new ReviewIssue("INSTRUCTIONS_MISSING", "动作执行说明尚未维护"));
        String reviewStatus = !"ACTIVE".equals(exercise.getStatus()) ? "INACTIVE"
                : !issues.isEmpty() ? "INCOMPLETE" : approved ? "ELIGIBLE" : "READY_FOR_REVIEW";
        return new AdminExerciseResponse(id, exercise.getName(), exercise.getEnglishName(), exercise.getDescription(),
                exercise.getDifficulty(), exercise.getDefaultRestSeconds(), exercise.getInstructions(),
                contraindications(exercise.getContraindicationsJson()), exercise.getStatus(), approved,
                issues.isEmpty(), reviewStatus, List.copyOf(issues),
                muscleRows.stream().map(r -> new AdminExerciseResponse.MuscleLink(r.muscle().getId(), r.muscle().getName(),
                        r.muscle().getStatus(), r.link().getMuscleRole())).toList(),
                equipmentRows.stream().map(r -> new AdminExerciseResponse.EquipmentLink(r.item().getId(), r.item().getName(),
                        r.item().getCategory(), r.item().getStatus(), Boolean.TRUE.equals(r.link().getRequired()),
                        r.link().getRequiredQuantity())).toList());
    }

    private List<String> contraindications(String value) {
        if (value == null) return null;
        try {
            Object parsed = json.readValue(value, Object.class);
            if (parsed instanceof List<?> values && values.stream().allMatch(v -> v instanceof String s && !s.isBlank())) {
                return values.stream().map(String.class::cast).toList();
            }
        } catch (JacksonException ignored) {
            // 旧数据格式不合法时仍须能打开详情，并由审核问题提示管理员修正。
        }
        return null;
    }

    private record MuscleRow(ExerciseMuscle link, MuscleGroup muscle) {}
    private record EquipmentRow(ExerciseEquipment link, Equipment item) {}
}
