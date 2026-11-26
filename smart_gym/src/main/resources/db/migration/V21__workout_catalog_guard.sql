CREATE TABLE agent_workout_catalog_guard (
    id BIGINT UNSIGNED NOT NULL,
    lock_scope VARCHAR(64) NOT NULL,

    created_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3),

    updated_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_workout_catalog_guard_scope (lock_scope)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci
  COMMENT='Agent 训练计划确认的公共目录并发锁';

INSERT INTO agent_workout_catalog_guard (
    id,
    lock_scope
) VALUES (
    1,
    'WORKOUT_CATALOG'
);