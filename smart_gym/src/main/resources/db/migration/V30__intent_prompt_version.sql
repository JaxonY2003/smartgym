-- Published intent classifier templates are packaged under prompts/intent-classifier/.
-- Publish a new version by adding a resource and switching enabled rows in one transaction.
CREATE TABLE prompt_version (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    prompt_name VARCHAR(128) NOT NULL,
    version VARCHAR(64) NOT NULL,
    content_sha256 CHAR(64) NOT NULL,
    enabled TINYINT(1) NOT NULL DEFAULT 0,
    active_prompt_name VARCHAR(128) GENERATED ALWAYS AS (CASE WHEN enabled = 1 THEN prompt_name END) STORED,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_prompt_version_name_version (prompt_name, version),
    UNIQUE KEY uk_prompt_version_active (active_prompt_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO prompt_version (prompt_name, version, content_sha256, enabled)
VALUES ('intent-classifier', 'v1', '2178becd44ce5e97b19922b43933a696305c70ba3405ef9fdbcc6af949993704', 1);

ALTER TABLE agent_run
    ADD CONSTRAINT fk_agent_run_prompt_version FOREIGN KEY (prompt_version_id) REFERENCES prompt_version (id);
