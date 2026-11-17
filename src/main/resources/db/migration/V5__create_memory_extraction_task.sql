create table memory_extraction_task
(
    id                BIGINT                                            NOT NULL AUTO_INCREMENT,
    user_id           BIGINT                                            NOT NULL,
    -- 需要抽取记忆的消息id
    source_message_id BIGINT                                            NOT NULL,
    -- 状态机，pending（待处理），running，succeeded，failed，cancelled
    status            VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'pending',
    -- 重试次数
    retry_count       INT                                               NOT NULL DEFAULT 0,
    -- 重试间隔时间
    interval_time     INT                                               NOT NULL DEFAULT 5,
    error_code        VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at        DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at        DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)ON UPDATE CURRENT_TIMESTAMP(6),

    PRIMARY KEY (id),
    -- 防止user表中没有这个用户
    CONSTRAINT memory_extraction_task_user FOREIGN KEY (user_id) REFERENCES `user` (id),
    -- 同一个用户的同一条消息，只允许有一条抽取记忆的任务
    CONSTRAINT unique_memory_extraction_task_source UNIQUE (user_id, source_message_id),
    CONSTRAINT check_memory_extraction_task_status CHECK (
        status in ('pending', 'running', 'succeeded', 'failed', 'cancelled')
        ),
    CONSTRAINT check_memory_extraction_task_interval CHECK (interval_time >= 0),
    CONSTRAINT check_memory_extraction_task_source CHECK (source_message_id > 0),
    CONSTRAINT check_memory_extraction_task_retry_count CHECK (retry_count >= 0),
    -- 索引快速的定位待处理的任务并重试
    INDEX             idx_memory_extraction_task_pending(status, updated_at, id),
    -- 页面查询当前用户最近更新的任务
    INDEX             idx_memory_extraction_task_user_updated (user_id, updated_at, id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;