package com.jaxon.smart_gym.profile.internal.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.profile.internal.entity.UserEquipment;

@Mapper
public interface UserEquipmentMapper extends BaseMapper<UserEquipment> {

    // All replacements lock the same owner row, even before any equipment is saved.
    @Select("""
            SELECT id
            FROM sys_user
            WHERE id = #{userId}
              AND status = 'ACTIVE'
              AND deleted_at IS NULL
            FOR UPDATE
            """)
    Long lockOwnerForEquipmentChange(@Param("userId") Long userId);

    @Select("""
            SELECT COUNT(*)
            FROM user_equipment_config
            WHERE user_id = #{userId}
            """)
    int countConfiguration(@Param("userId") Long userId);

    @Insert("""
            INSERT INTO user_equipment_config (user_id)
            VALUES (#{userId})
            ON DUPLICATE KEY UPDATE
                updated_at = CURRENT_TIMESTAMP(3)
            """)
    int markConfigured(@Param("userId") Long userId);
}
