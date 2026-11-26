-- Agent 训练候选只允许使用已审核的动作；本迁移不会自动批准现有种子数据。
-- 审核约定：动作可按组数/次数表达；PRIMARY 肌群、禁忌 JSON、休息时间完整；
-- 必需器械关系齐全，实体器械数量显式维护；徒手动作显式关联 BODYWEIGHT。
ALTER TABLE exercise_equipment
    ADD COLUMN required_quantity INT UNSIGNED NULL
    COMMENT '必需实体器械数量；NULL 表示尚未维护' AFTER required;

ALTER TABLE exercise
    ADD COLUMN agent_plan_eligible TINYINT(1) NOT NULL DEFAULT 0
    COMMENT '是否已审核可用于当前 Agent 训练计划' AFTER status;
