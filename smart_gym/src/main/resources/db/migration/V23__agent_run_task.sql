CREATE TABLE agent_run_task (
    run_id VARCHAR(64) NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    request_json JSON NOT NULL,
    trace_id VARCHAR(128) NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'READY',
    execution_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    attempt_count INT UNSIGNED NOT NULL DEFAULT 0,
    available_at DATETIME(3) NOT NULL,
    claimed_at DATETIME(3) NULL,
    heartbeat_at DATETIME(3) NULL,
    lease_until DATETIME(3) NULL,
    completed_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (run_id),
    KEY idx_agent_task_ready (
        state,
        available_at,
        created_at,
        run_id
    ),
    KEY idx_agent_task_expired (state, lease_until, run_id),
    CONSTRAINT fk_agent_run_task_run FOREIGN KEY (run_id) REFERENCES agent_run (id),
    CONSTRAINT fk_agent_run_task_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT chk_agent_run_task_state CHECK (
        state IN (
            'READY',
            'RUNNING',
            'SUCCEEDED',
            'FAILED'
        )
    )
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'Agent 后台执行任务';

-- 前提：旧实例已经全部停止，不再有旧 worker 写入。
-- 只结束没有任务记录的历史 RUNNING。
UPDATE agent_run r
SET
    r.status = 'FAILED',
    r.error_code = 'AGENT_EXECUTION_INTERRUPTED',
    r.error_message = '服务升级时原执行已中断，请重新发起请求',
    r.completed_at = UTC_TIMESTAMP(3),
    r.updated_at = UTC_TIMESTAMP(3)
WHERE
    r.status = 'RUNNING'
    AND NOT EXISTS (
        SELECT 1
        FROM agent_run_task t
        WHERE
            t.run_id = r.id
    );