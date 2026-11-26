package com.jaxon.smart_gym.agent.internal.mapper;

import java.time.LocalDateTime;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.jaxon.smart_gym.agent.internal.entity.IdempotencyRecord;

@Mapper
public interface IdempotencyRecordMapper extends BaseMapper<IdempotencyRecord> {

    @Select("""
            SELECT *
            FROM idempotency_record
            WHERE user_id = #{userId}
              AND idempotency_key = #{idempotencyKey}
              AND request_path = #{requestPath}
            FOR UPDATE
            """)
    IdempotencyRecord selectOwnedForUpdate(
            @Param("userId") Long userId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestPath") String requestPath);

    @Update("""
            UPDATE idempotency_record
            SET request_hash = #{requestHash},
                status = 'PROCESSING',
                response_status = NULL,
                response_body_json = NULL,
                expires_at = #{expiresAt},
                updated_at = #{now}
            WHERE id = #{id}
              AND user_id = #{userId}
              AND expires_at <= #{now}

            """)
    int restartExpired(
            @Param("id") Long id,
            @Param("userId") Long userId,
            @Param("requestHash") String requestHash,
            @Param("expiresAt") LocalDateTime expiresAt,
            @Param("now") LocalDateTime now);

    /**
     * 只有当前请求占用的 PROCESSING 记录才能完成。
     */
    @Update("""
            UPDATE idempotency_record
            SET status = 'COMPLETED',
                response_status = #{responseStatus},
                response_body_json = #{responseBodyJson},
                expires_at = #{expiresAt},
                updated_at = #{now}
            WHERE id = #{id}
              AND user_id = #{userId}
              AND request_hash = #{requestHash}
              AND status = 'PROCESSING'
            """)
    int completeProcessing(
            @Param("id") Long id,
            @Param("userId") Long userId,
            @Param("requestHash") String requestHash,
            @Param("responseStatus") Integer responseStatus,
            @Param("responseBodyJson") String responseBodyJson,
            @Param("expiresAt") LocalDateTime expiresAt,
            @Param("now") LocalDateTime now);

}
