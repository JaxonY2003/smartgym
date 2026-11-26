-- Build the knowledge catalog for Flyway-managed databases. Rebuild the old
-- bootstrap index with the Chinese tokenizer when it already exists.
CREATE TABLE IF NOT EXISTS knowledge_source (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    source_name VARCHAR(128) NOT NULL,
    source_type VARCHAR(32) NOT NULL,
    source_url VARCHAR(1024) NULL,
    publisher VARCHAR(255) NULL,
    license VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_knowledge_source_type (source_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识来源';

CREATE TABLE IF NOT EXISTS knowledge_document (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    source_id BIGINT UNSIGNED NULL,
    title VARCHAR(255) NOT NULL,
    document_type VARCHAR(64) NOT NULL,
    content LONGTEXT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    source_url VARCHAR(1024) NULL,
    version VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
    published_at DATE NULL,
    metadata_json JSON NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_knowledge_document_hash_version (content_hash, version),
    KEY idx_knowledge_document_type_status (document_type, status),
    CONSTRAINT fk_knowledge_document_source FOREIGN KEY (source_id) REFERENCES knowledge_source (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识文档';

CREATE TABLE IF NOT EXISTS knowledge_chunk (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    document_id BIGINT UNSIGNED NOT NULL,
    chunk_no INT UNSIGNED NOT NULL,
    content LONGTEXT NOT NULL,
    content_hash CHAR(64) NOT NULL,
    embedding_model VARCHAR(128) NULL,
    embedding_json JSON NULL,
    metadata_json JSON NULL,
    token_count INT UNSIGNED NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'INDEXED',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_knowledge_chunk_document_no (document_id, chunk_no),
    KEY idx_knowledge_chunk_status (status),
    FULLTEXT KEY ft_knowledge_chunk_content (content),
    CONSTRAINT fk_knowledge_chunk_document FOREIGN KEY (document_id) REFERENCES knowledge_document (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识文档分块和向量';

ALTER TABLE knowledge_chunk DROP INDEX ft_knowledge_chunk_content;
ALTER TABLE knowledge_chunk
    ADD FULLTEXT KEY ft_knowledge_chunk_content (content) WITH PARSER ngram;

ALTER TABLE agent_run ADD COLUMN knowledge_sources_json JSON NULL;
