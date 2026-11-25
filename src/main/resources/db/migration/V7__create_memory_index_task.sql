CREATE TABLE memory_index_task
(
    id             BIGINT                                            NOT NULL AUTO_INCREMENT,
    user_id        BIGINT                                            NOT NULL,
    memory_id      BIGINT                                            NOT NULL,
    memory_version BIGINT                                            NOT NULL,
    status         VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'pending',
    retry_count    INT                                               NOT NULL DEFAULT 0,
    interval_time  INT                                               NOT NULL DEFAULT 0,
    error_code     VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at     DATETIME(6)                                       NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at     DATETIME(6)                                       NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT memory_index_task_user FOREIGN KEY (user_id) REFERENCES `user` (id),
    CONSTRAINT memory_index_task_memory FOREIGN KEY (memory_id) REFERENCES memory (id),
    CONSTRAINT unique_memory_index_task_version UNIQUE (user_id, memory_id, memory_version),
    CONSTRAINT check_memory_index_task_version CHECK (memory_version >= 1),
    CONSTRAINT check_memory_index_task_status CHECK (status IN ('pending', 'running', 'succeeded', 'failed')),
    CONSTRAINT check_memory_index_task_retry_count CHECK (retry_count >= 0),
    CONSTRAINT check_memory_index_task_interval CHECK (interval_time >= 0),
    INDEX idx_memory_index_task_pending (status, updated_at, id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;