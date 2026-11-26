package com.jaxon.smart_gym.nutrition.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.nutrition.internal.entity.MealRecord;

@Mapper
public interface MealRecordMapper extends BaseMapper<MealRecord> {
    @Select("SELECT id FROM sys_user WHERE id = #{userId} AND deleted_at IS NULL FOR UPDATE")
    Long lockOwnerForNutritionChange(@Param("userId") Long userId);

    @Select("""
            SELECT id FROM meal_record
            WHERE user_id = #{userId} AND confirmed_run_id = #{runId}
              AND input_source = 'AGENT' AND confirmed_by_user = 1
            """)
    Long findConfirmedAgentMealId(@Param("userId") Long userId, @Param("runId") String runId);
}
