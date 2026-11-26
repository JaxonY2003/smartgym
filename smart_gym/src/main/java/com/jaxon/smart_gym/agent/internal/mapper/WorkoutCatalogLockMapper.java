package com.jaxon.smart_gym.agent.internal.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WorkoutCatalogLockMapper {
    @Select("""
            SELECT id
            FROM agent_workout_catalog_guard
            WHERE id = 1
            FOR SHARE
            """)
    Long lockShared();

    @Select("""
            SELECT id
            FROM agent_workout_catalog_guard
            WHERE id = 1
            FOR UPDATE
            """)
    Long lockExclusive();
}
