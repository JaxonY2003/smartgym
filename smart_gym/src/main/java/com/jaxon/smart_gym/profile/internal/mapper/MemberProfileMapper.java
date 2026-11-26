package com.jaxon.smart_gym.profile.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.profile.internal.entity.MemberProfile;

@Mapper
public interface MemberProfileMapper extends BaseMapper<MemberProfile> {

    /**
     * 锁住用户行，串行化同一用户的档案、健康限制修改。
     *
     * 调用要求：
     * 1. 已开启事务。
     * 2. 在查询档案、健康限制等业务数据之前调用。
     * 3. 后续查询和修改都在同一个事务内完成。
     *
     * 锁定目标与 Agent 确认、用户器械修改保持一致：
     * sys_user 中当前用户对应的行。
     */
    @Select("""
            SELECT id
            FROM sys_user
            WHERE id = #{userId}
              AND deleted_at IS NULL
            FOR UPDATE
            """)
    Long lockOwnerForProfileChange(@Param("userId") Long userId);
}
