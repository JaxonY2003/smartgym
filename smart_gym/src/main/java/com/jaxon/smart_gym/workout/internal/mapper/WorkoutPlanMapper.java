package com.jaxon.smart_gym.workout.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.workout.internal.entity.WorkoutPlan;

@Mapper
public interface WorkoutPlanMapper extends BaseMapper<WorkoutPlan> {

    @Update("""
            UPDATE workout_plan SET superseded_by_plan_id=#{planId}, version=version+1
            WHERE user_id=#{userId} AND id<>#{planId} AND deleted_at IS NULL
              AND COALESCE(revision_root_plan_id,id)=#{rootId}
              AND (status IN ('ACTIVE','PAUSED') OR id=#{parentId} OR superseded_by_plan_id IS NOT NULL)
            """)
    int moveFamilyToHistory(@Param("userId") Long userId, @Param("planId") Long planId,
            @Param("rootId") Long rootId, @Param("parentId") Long parentId);

    @Select("""
            SELECT p.* FROM workout_plan_revision_history h
            JOIN workout_plan p ON p.id=h.result_plan_id AND p.user_id=h.user_id
            WHERE h.user_id=#{userId} AND h.run_id=#{runId}
            """)
    WorkoutPlan selectRevisionResult(@Param("userId") Long userId, @Param("runId") String runId);

    @Insert("""
            INSERT INTO workout_plan_revision_history(user_id,run_id,base_plan_id,result_plan_id,save_mode,before_json,after_json)
            VALUES (#{userId},#{runId},#{baseId},#{resultId},#{mode},#{before},#{after})
            """)
    int insertRevisionHistory(@Param("userId") Long userId, @Param("runId") String runId,
            @Param("baseId") Long baseId, @Param("resultId") Long resultId, @Param("mode") String mode,
            @Param("before") String before, @Param("after") String after);

    // A stable per-user lock also serializes activations when there are no ACTIVE
    // plans yet.
    // Call inside the same transaction, before reading or changing the user's
    // plans.
    @Select("SELECT id FROM sys_user WHERE id = #{userId} AND deleted_at IS NULL FOR UPDATE")
    Long lockOwnerForPlanChange(@Param("userId") Long userId);

    @Update("""
            UPDATE workout_plan
            SET status = 'PAUSED', version = version + 1
            WHERE user_id = #{userId}
              AND status = 'ACTIVE'
              AND id <> #{planId}
              AND deleted_at IS NULL
            """)
    int pauseOtherActivePlans(@Param("userId") Long userId, @Param("planId") Long planId);

    @Select("""
            SELECT *
            FROM workout_plan
            WHERE id = #{planId}
              AND user_id = #{userId}
              AND deleted_at IS NULL
            FOR UPDATE
            """)
    WorkoutPlan selectRevisionSourceForUpdate(
            @Param("userId") Long userId,
            @Param("planId") Long planId);
}
