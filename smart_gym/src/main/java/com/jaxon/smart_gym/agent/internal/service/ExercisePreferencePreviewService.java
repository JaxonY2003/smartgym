package com.jaxon.smart_gym.agent.internal.service;

import java.util.List;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ExercisePreferencePreviewService {
    private final JdbcTemplate jdbc;

    /**
     * sealed interface 密封接口
     * Result 不允许任意类实现 只允许 Resolved 和 NeedsClarification 这两个类型去实现它。
     */
    public sealed interface Result permits Resolved, NeedsClarification {
    }

    public record Resolved(long exerciseId, String exerciseName) implements Result {
    }

    public record NeedsClarification(String message) implements Result {
    }

    private record ExerciseMatch(long id, String name, String englishName, boolean exact) {
        String label() {
            return englishName == null || englishName.isBlank()
                    ? name
                    : name + "（" + englishName + "）";
        }
    }

    public Result prepare(String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            return new NeedsClarification("你希望长期避开哪个动作？请告诉我一个动作名称。");
        }

        String name = exerciseName.strip();

        List<ExerciseMatch> matches = jdbc.query("""
                SELECT id, name, english_name,
                       (name = ? OR COALESCE(english_name = ?, FALSE)) AS exact_match
                FROM exercise
                WHERE status = 'ACTIVE'
                  AND (name = ? OR english_name = ?
                       OR LOCATE(?, name) > 0 OR LOCATE(?, english_name) > 0)
                ORDER BY exact_match DESC, name, id
                LIMIT 5
                """,
                (rs, rowNum) -> new ExerciseMatch(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("english_name"),
                        rs.getBoolean("exact_match")),
                name, name, name, name, name, name);

        if (matches.isEmpty()) {
            return new NeedsClarification(
                    "动作目录里没有找到「" + name + "」，请提供更具体的名称。");
        }

        ExerciseMatch first = matches.getFirst();
        if (first.exact() && (matches.size() == 1 || !matches.get(1).exact())) {
            return new Resolved(first.id(), first.name());
        }

        String options = matches.stream()
                .map(ExerciseMatch::label)
                .distinct()
                .collect(Collectors.joining("、"));

        return new NeedsClarification(
                "找到这些相关动作：" + options + "。你希望长期避开哪一个？请回复完整名称。");

    }
}
