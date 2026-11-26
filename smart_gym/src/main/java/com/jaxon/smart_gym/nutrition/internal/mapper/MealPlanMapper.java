package com.jaxon.smart_gym.nutrition.internal.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.nutrition.internal.dto.response.MealPlanFoodCandidate;
import com.jaxon.smart_gym.nutrition.internal.entity.MealPlan;

@Mapper
public interface MealPlanMapper extends BaseMapper<MealPlan> {
    @Select("""
            SELECT EXISTS(SELECT 1 FROM dietary_restriction WHERE user_id = #{userId} AND active = 1)
                OR EXISTS(SELECT 1 FROM nutrition_profile WHERE user_id = #{userId}
                          AND diet_type IS NOT NULL AND diet_type != 'OMNIVORE')
            """)
    boolean hasUnverifiableDietRestrictions(@Param("userId") Long userId);

    @Select("""
            SELECT EXISTS(SELECT 1 FROM food_preference
                          WHERE user_id = #{userId} AND preference_type = 'DISLIKED_FOOD'
                            AND (food_id = #{foodId} OR preference_value = #{name}))
            """)
    boolean isDislikedFood(@Param("userId") Long userId, @Param("foodId") Long foodId,
            @Param("name") String name);

    @Select("""
            WITH eligible AS (
                SELECT f.id AS foodId, f.name, c.name AS category, n.serving_unit AS unit,
                       n.serving_amount AS servingAmount, n.calories, n.protein_g AS proteinG,
                       n.carbohydrate_g AS carbohydrateG, n.fat_g AS fatG, f.category_id,
                       ROW_NUMBER() OVER (PARTITION BY f.id, n.serving_unit
                         ORDER BY (n.serving_amount != 100), n.id) AS serving_rank
                FROM food f JOIN food_nutrition n ON n.food_id = f.id
                LEFT JOIN food_category c ON c.id = f.category_id
                WHERE f.status = 'ACTIVE' AND n.serving_unit IN ('g', 'ml') AND n.serving_amount > 0
                  AND NOT EXISTS (SELECT 1 FROM food_allergen fa JOIN food_allergy ua
                                  ON ua.allergen_id = fa.allergen_id
                                  WHERE fa.food_id = f.id AND ua.user_id = #{userId} AND ua.active = 1)
                  AND NOT EXISTS (SELECT 1 FROM food_preference p WHERE p.user_id = #{userId}
                                  AND p.preference_type = 'DISLIKED_FOOD'
                                  AND (p.food_id = f.id OR p.preference_value = f.name))
            ), ranked AS (
                SELECT eligible.*, ROW_NUMBER() OVER (PARTITION BY category_id ORDER BY foodId, unit) AS category_rank
                FROM eligible WHERE serving_rank = 1
            )
            SELECT foodId, name, category, unit, servingAmount, calories, proteinG, carbohydrateG, fatG
            FROM ranked ORDER BY category_rank, category_id, foodId, unit LIMIT 36
            """)
    List<MealPlanFoodCandidate> listAgentCandidates(@Param("userId") Long userId);
}
