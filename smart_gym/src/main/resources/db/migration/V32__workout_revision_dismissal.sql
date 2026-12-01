ALTER TABLE agent_conversation
    ADD COLUMN workout_revision_dismissed_version BIGINT NOT NULL DEFAULT 0
    COMMENT '用户已退出的训练计划修订快照版本上限';
