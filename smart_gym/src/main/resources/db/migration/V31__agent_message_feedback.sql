-- 每位用户对同一条 Agent 回答最多保存一条评价。
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS agent_feedback (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NOT NULL,
    conversation_id VARCHAR(64) NOT NULL,
    message_id VARCHAR(64) NOT NULL,
    rating TINYINT UNSIGNED NOT NULL,
    tags_json JSON NULL,
    comment VARCHAR(2000) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    CONSTRAINT ck_agent_feedback_rating CHECK (rating BETWEEN 1 AND 5),
    UNIQUE KEY uk_agent_feedback_user_message (user_id, message_id),
    CONSTRAINT fk_agent_feedback_user FOREIGN KEY (user_id) REFERENCES sys_user (id),
    CONSTRAINT fk_agent_feedback_conversation FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id),
    CONSTRAINT fk_agent_feedback_message FOREIGN KEY (message_id) REFERENCES agent_message (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='Agent 用户反馈';
