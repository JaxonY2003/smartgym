-- SmartGym Copilot - V16: explicit equipment quantities and saved configuration state.
-- Quantity counts physical units; dumbbells are counted individually, not in pairs.

SET NAMES utf8mb4;
SET time_zone = '+00:00';

ALTER TABLE user_equipment
    ALTER COLUMN quantity DROP DEFAULT;

-- A row remains even when the user explicitly saves an empty equipment list.
CREATE TABLE user_equipment_config (
    user_id BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id),
    CONSTRAINT fk_user_equipment_config_user
        FOREIGN KEY (user_id) REFERENCES sys_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
COMMENT='用户器械配置状态，保留已保存的空配置';

-- Existing relations prove a configuration was saved, but cannot reveal quantities
-- that older code previously replaced with its hard-coded value of 1.
INSERT INTO user_equipment_config (user_id)
SELECT DISTINCT user_id
FROM user_equipment;
