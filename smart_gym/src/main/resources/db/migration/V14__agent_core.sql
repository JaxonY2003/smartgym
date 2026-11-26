-- SmartGym Copilot - V14: Agent core conversation, run and audit tables.
-- Agent IDs are application-generated strings such as conv_xxx, msg_xxx and run_xxx.
-- The message/run cross references are intentionally indexed logical links rather than
-- foreign keys so that the initial user message and its run can be created atomically
-- without a circular foreign-key dependency.

SET NAMES utf8mb4;
SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS agent_conversation (
    id VARCHAR(64) NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    title VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    last_message_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_agent_conversation_user_status_time (user_id, status, last_message_at, id),
    CONSTRAINT fk_agent_conversation_user
        FOREIGN KEY (user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='Agent 会话';

CREATE TABLE IF NOT EXISTS agent_message (
    id VARCHAR(64) NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    run_id VARCHAR(64) NULL,
    sequence_no INT UNSIGNED NOT NULL,
    role VARCHAR(16) NOT NULL,
    content LONGTEXT NOT NULL,
    content_json JSON NULL,
    client_message_id VARCHAR(128) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_message_conversation_sequence (conversation_id, sequence_no),
    UNIQUE KEY uk_agent_message_client_id (conversation_id, client_message_id),
    KEY idx_agent_message_conversation_created (conversation_id, created_at, id),
    KEY idx_agent_message_run (run_id),
    CONSTRAINT fk_agent_message_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='Agent 消息';

CREATE TABLE IF NOT EXISTS agent_run (
    id VARCHAR(64) NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    request_message_id VARCHAR(64) NULL,
    intent VARCHAR(64) NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'RUNNING',
    draft_type VARCHAR(64) NULL,
    draft_json JSON NULL,
    draft_expires_at DATETIME(3) NULL,
    confirmation_status VARCHAR(32) NOT NULL DEFAULT 'NOT_REQUIRED',
    model_name VARCHAR(128) NULL,
    prompt_version_id BIGINT UNSIGNED NULL,
    input_tokens INT UNSIGNED NULL,
    output_tokens INT UNSIGNED NULL,
    first_token_ms INT UNSIGNED NULL,
    total_duration_ms INT UNSIGNED NULL,
    error_code VARCHAR(64) NULL,
    error_message VARCHAR(1000) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    completed_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_agent_run_conversation_created (conversation_id, created_at, id),
    KEY idx_agent_run_user_status_created (user_id, status, created_at, id),
    KEY idx_agent_run_request_message (request_message_id),
    CONSTRAINT fk_agent_run_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id),
    CONSTRAINT fk_agent_run_user
        FOREIGN KEY (user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='Agent 运行记录';

CREATE TABLE IF NOT EXISTS agent_step (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id VARCHAR(64) NOT NULL,
    step_no INT UNSIGNED NOT NULL,
    node VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL,
    input_json JSON NULL,
    output_json JSON NULL,
    error_message VARCHAR(1000) NULL,
    duration_ms INT UNSIGNED NULL,
    started_at DATETIME(3) NULL,
    ended_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_step_run_no (run_id, step_no),
    KEY idx_agent_step_run_order (run_id, step_no, id),
    CONSTRAINT fk_agent_step_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='Agent 运行步骤';

CREATE TABLE IF NOT EXISTS agent_tool_call (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    run_id VARCHAR(64) NOT NULL,
    tool_call_id VARCHAR(128) NOT NULL,
    tool_name VARCHAR(128) NOT NULL,
    request_json JSON NULL,
    response_json JSON NULL,
    status VARCHAR(32) NOT NULL,
    duration_ms INT UNSIGNED NULL,
    error_message VARCHAR(1000) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_tool_call_run_call (run_id, tool_call_id),
    KEY idx_agent_tool_call_run_created (run_id, created_at, id),
    KEY idx_agent_tool_call_name_created (tool_name, created_at, id),
    CONSTRAINT fk_agent_tool_call_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='Agent 工具调用';

CREATE TABLE IF NOT EXISTS idempotency_record (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_path VARCHAR(255) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PROCESSING',
    response_status SMALLINT UNSIGNED NULL,
    response_body_json JSON NULL,
    expires_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_idempotency_user_key_path (user_id, idempotency_key, request_path),
    KEY idx_idempotency_expires (expires_at),
    CONSTRAINT fk_idempotency_user
        FOREIGN KEY (user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='幂等请求记录';

CREATE TABLE IF NOT EXISTS audit_log (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NULL,
    actor_type VARCHAR(32) NOT NULL,
    action VARCHAR(128) NOT NULL,
    resource_type VARCHAR(64) NULL,
    resource_id VARCHAR(64) NULL,
    request_id VARCHAR(128) NULL,
    run_id VARCHAR(64) NULL,
    detail_json JSON NULL,
    client_ip VARCHAR(64) NULL,
    user_agent VARCHAR(512) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_audit_log_user_created (user_id, created_at, id),
    KEY idx_audit_log_run_created (run_id, created_at, id),
    KEY idx_audit_log_action_created (action, created_at, id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='系统和 Agent 审计日志';
