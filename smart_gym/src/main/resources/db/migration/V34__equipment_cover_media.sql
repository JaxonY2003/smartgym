-- 文件先登记为 UPLOADING，再执行对象存储操作，保证异常退出后仍可回收。
CREATE TABLE media_asset (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    bucket VARCHAR(63) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_key VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    content_type VARCHAR(32) NOT NULL,
    size_bytes BIGINT UNSIGNED NOT NULL,
    width INT UNSIGNED NOT NULL,
    height INT UNSIGNED NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'UPLOADING',
    uploaded_by BIGINT UNSIGNED NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    deleted_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_media_object (bucket, object_key),
    KEY idx_media_cleanup (status, created_at),
    CONSTRAINT fk_media_uploader FOREIGN KEY (uploaded_by) REFERENCES sys_user (id),
    CONSTRAINT chk_media_status CHECK (status IN ('UPLOADING','READY','DELETE_PENDING','DELETED')),
    CONSTRAINT chk_media_dimensions CHECK (width > 0 AND height > 0 AND size_bytes > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='目录图片资源';

ALTER TABLE equipment
    ADD COLUMN cover_asset_id BIGINT UNSIGNED NULL COMMENT '器械类型封面',
    ADD KEY idx_equipment_cover (cover_asset_id),
    ADD CONSTRAINT fk_equipment_cover FOREIGN KEY (cover_asset_id) REFERENCES media_asset (id);
