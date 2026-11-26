ALTER TABLE idempotency_record
    MODIFY COLUMN idempotency_key VARCHAR(128)
        CHARACTER SET utf8mb4
        COLLATE utf8mb4_0900_bin
        NOT NULL,
    MODIFY COLUMN request_path VARCHAR(255)
        CHARACTER SET utf8mb4
        COLLATE utf8mb4_0900_bin
        NOT NULL;