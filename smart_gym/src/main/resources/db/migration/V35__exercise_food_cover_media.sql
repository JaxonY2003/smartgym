-- 动作与食物共用目录图片资源表，原动作 thumbnail_url 保留兼容已有外部图片。
ALTER TABLE exercise
    ADD COLUMN cover_asset_id BIGINT UNSIGNED NULL COMMENT '动作封面',
    ADD KEY idx_exercise_cover (cover_asset_id),
    ADD CONSTRAINT fk_exercise_cover FOREIGN KEY (cover_asset_id) REFERENCES media_asset (id);

ALTER TABLE food
    ADD COLUMN cover_asset_id BIGINT UNSIGNED NULL COMMENT '食物封面',
    ADD KEY idx_food_cover (cover_asset_id),
    ADD CONSTRAINT fk_food_cover FOREIGN KEY (cover_asset_id) REFERENCES media_asset (id);
