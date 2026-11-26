-- SmartGym Copilot - V22
-- 消息提交幂等与会话消息序号。
--
-- 执行迁移时应暂停应用写入，并等待正在运行的 Agent 任务结束。
-- 不要修改已经应用的 V14。

-- 1. 会话保存已经分配的最后一个消息序号。
ALTER TABLE agent_conversation
    ADD COLUMN last_message_sequence INT UNSIGNED NOT NULL DEFAULT 0
        COMMENT '当前会话已分配的最后一个消息序号'
        AFTER last_message_at;

-- 2. 从历史消息中初始化序号。
UPDATE agent_conversation c
LEFT JOIN (
    SELECT
        conversation_id,
        MAX(sequence_no) AS max_sequence
    FROM agent_message
    GROUP BY conversation_id
) m ON m.conversation_id = c.id
SET c.last_message_sequence = COALESCE(m.max_sequence, 0);

-- 3. 新消息保存请求指纹。
-- 历史消息没有完整 context，不伪造历史指纹。
ALTER TABLE agent_message
    ADD COLUMN request_hash CHAR(64)
        CHARACTER SET ascii
        COLLATE ascii_bin
        NULL
        COMMENT '用户消息请求指纹，历史消息及非用户消息可为空'
        AFTER client_message_id;

-- 4. clientMessageId 区分大小写。
-- 现有唯一索引继续生效。
ALTER TABLE agent_message
    MODIFY COLUMN client_message_id VARCHAR(128)
        CHARACTER SET utf8mb4
        COLLATE utf8mb4_0900_bin
        NULL;

-- 5. 一个用户消息最多关联一个 Run。
-- 历史重复数据存在时，这条迁移应失败，由人工核实历史关联。
ALTER TABLE agent_run
    DROP INDEX idx_agent_run_request_message,
    ADD UNIQUE KEY uk_agent_run_request_message (request_message_id);