package com.jaxon.smart_gym.profile.internal.service;

import java.util.List;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jaxon.smart_gym.common.exception.BusinessException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AvoidedExerciseService {

    private final JdbcTemplate jdbc;

    public record Item(long exerciseId, String exerciseName) {
    }

    public List<Item> list(long userId) {
        return jdbc.query("""
                SELECT p.exercise_id, e.name
                FROM user_avoided_exercise p
                JOIN exercise e ON e.id = p.exercise_id
                WHERE p.user_id = ?
                ORDER BY p.exercise_id
                """, (rs, rowNum) -> new Item(
                rs.getLong("exercise_id"), rs.getString("name")), userId);
    }

    @Transactional
    public void add(long userId, long exerciseId) {
        validateExerciseId(exerciseId);
        lockPreferenceOwner(userId);

        boolean exists = !jdbc.queryForList("""
                SELECT id
                FROM exercise
                WHERE id = ?
                FOR SHARE
                """, Long.class, exerciseId).isEmpty();

        if (!exists) {
            throw new BusinessException(
                    "EXERCISE_NOT_FOUND",
                    "训练动作不存在",
                    HttpStatus.NOT_FOUND);
        }

        jdbc.update("""
                INSERT INTO user_avoided_exercise (user_id, exercise_id)
                VALUES (?, ?)
                ON DUPLICATE KEY UPDATE
                    exercise_id = user_avoided_exercise.exercise_id
                """, userId, exerciseId);
    }

    @Transactional
    public void remove(long userId, long exerciseId) {
        validateExerciseId(exerciseId);
        lockPreferenceOwner(userId);

        jdbc.update("""
                DELETE FROM user_avoided_exercise
                WHERE user_id = ? AND exercise_id = ?
                """, userId, exerciseId);
    }

    public Set<Long> listAvoidedExerciseIds(long userId) {
        return Set.copyOf(jdbc.queryForList("""
                SELECT exercise_id
                FROM user_avoided_exercise
                WHERE user_id = ?
                """, Long.class, userId));
    }

    private static void validateExerciseId(long exerciseId) {
        if (exerciseId <= 0) {
            throw new BusinessException(
                    "VALIDATION_ERROR", "动作 ID 必须大于 0",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }

    private void lockPreferenceOwner(long userId) {
        boolean active = !jdbc.queryForList("""
                SELECT id
                FROM sys_user
                WHERE id = ?
                  AND status = 'ACTIVE'
                  AND deleted_at IS NULL
                FOR UPDATE
                """, Long.class, userId).isEmpty();

        if (!active) {
            throw new BusinessException(
                    "AUTH_TOKEN_INVALID",
                    "登录状态无效，请重新登录",
                    HttpStatus.UNAUTHORIZED);
        }
    }

}
