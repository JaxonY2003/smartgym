CREATE TABLE agent_workout_task_snapshot (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,

    user_id BIGINT UNSIGNED NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,

    source_run_id VARCHAR(64) NOT NULL,
    source_request_message_id VARCHAR(64) NOT NULL,
    source_request_sequence_no INT UNSIGNED NOT NULL,

    published_message_id VARCHAR(64) NOT NULL,
    published_sequence_no INT UNSIGNED NOT NULL,

    state_version BIGINT UNSIGNED NOT NULL,
    state_json JSON NOT NULL,

    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),

    PRIMARY KEY (id),

    UNIQUE KEY uk_agent_workout_state_run (source_run_id),

    UNIQUE KEY uk_agent_workout_state_message (
        published_message_id
    ),

    UNIQUE KEY uk_agent_workout_state_version (
        conversation_id,
        state_version
    ),

    KEY idx_agent_workout_state_visible (
        user_id,
        conversation_id,
        published_sequence_no
    ),

    CONSTRAINT fk_agent_workout_state_user
        FOREIGN KEY (user_id)
        REFERENCES sys_user (id),

    CONSTRAINT fk_agent_workout_state_conversation
        FOREIGN KEY (conversation_id)
        REFERENCES agent_conversation (id),

    CONSTRAINT fk_agent_workout_state_run
        FOREIGN KEY (source_run_id)
        REFERENCES agent_run (id),

    CONSTRAINT fk_agent_workout_state_request
        FOREIGN KEY (source_request_message_id)
        REFERENCES agent_message (id),

    CONSTRAINT fk_agent_workout_state_published
        FOREIGN KEY (published_message_id)
        REFERENCES agent_message (id),

    CONSTRAINT chk_agent_workout_state_version
        CHECK (state_version >= 1),

    CONSTRAINT chk_agent_workout_state_sequence
        CHECK (
            source_request_sequence_no > 0
            AND published_sequence_no > source_request_sequence_no
        ),

    CONSTRAINT chk_agent_workout_state_json
        CHECK (JSON_TYPE(state_json) = 'OBJECT')
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Agent 会话训练任务状态快照';