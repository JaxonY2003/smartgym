CREATE TABLE IF NOT EXISTS user_equipment (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NOT NULL,
    equipment_id BIGINT UNSIGNED NOT NULL,
    quantity INT UNSIGNED NOT NULL DEFAULT 1,
    active TINYINT(1) NOT NULL DEFAULT 1,
    note VARCHAR(500) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (id),

    UNIQUE KEY uk_user_equipment_user_equipment (
        user_id,
        equipment_id
    ),

    KEY idx_user_equipment_user_active (
        user_id,
        active
    ),

    CONSTRAINT fk_user_equipment_user
        FOREIGN KEY (user_id)
        REFERENCES sys_user (id),

    CONSTRAINT fk_user_equipment_equipment
        FOREIGN KEY (equipment_id)
        REFERENCES equipment (id)
) ENGINE=InnoDB
DEFAULT CHARSET=utf8mb4
COLLATE=utf8mb4_0900_ai_ci
COMMENT='用户可使用的训练器械';