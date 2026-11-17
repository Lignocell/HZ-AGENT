CREATE TABLE memory
(
    id                       BIGINT                                             NOT NULL AUTO_INCREMENT,
    user_id                  BIGINT                                             NOT NULL,
    -- profile:画像;preference:偏好;event:经历或目标
    type                     VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin  NOT NULL,
    -- 画像和偏好使用固定的key，event不使用
    memory_key               VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NULL,
    content                  VARCHAR(1000)                                      NOT NULL,
    -- 哪个message中抽取到的记忆
    source_message_id        BIGINT                                             NULL,
    -- 用户原话
    evidence                 TEXT                                               NULL,
    -- active,pending（待确认）,superseded（已替代）,deleted
    status                   VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin  NOT NULL,
    version                  BIGINT                                             NOT NULL DEFAULT 1,
    created_at               DATETIME(6)                                        NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at               DATETIME(6)                                        NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

    -- 同一个用户、同一个画像或偏好字段，最多只允许保存一个有效值
    active_key               VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS (
        IF(type IN ('profile', 'preference') AND status = 'active', memory_key, NULL)
        ) STORED,

    -- 同用户不能存在入库文本完全相同的事件
    active_event_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS (
        IF(type = 'event' AND status = 'active', SHA2(content, 256), NULL)
        ) STORED,
    PRIMARY KEY (id),
    -- 外键约束
    CONSTRAINT memory_user FOREIGN KEY (user_id) REFERENCES `user` (id),
    CONSTRAINT unique_memory_active_key UNIQUE (user_id, active_key),
    CONSTRAINT unique_memory_active_event UNIQUE (user_id, active_event_fingerprint),
    CONSTRAINT check_memory_type CHECK ( type IN ('profile', 'preference', 'event') ),
    CONSTRAINT check_memory_status CHECK ( status IN ('active', 'pending', 'superseded', 'deleted') ),
    CONSTRAINT check_memory_version CHECK ( version >= 1 ),
    CONSTRAINT check_memory_content CHECK (CHAR_LENGTH(TRIM(content)) > 0), -- 内容不能是空字符串
    CONSTRAINT check_memory_key CHECK (
        (
            type IN ('profile', 'preference') AND memory_key IS NOT NULL AND CHAR_LENGTH((TRIM(memory_key))) > 0
            ) OR (
            type = 'event' AND memory_key IS NULL
            )
        ),
    CONSTRAINT check_memory_source CHECK (
        (
            source_message_id IS NULL AND evidence IS NULL
            ) OR (
            source_message_id IS NOT NULL AND source_message_id > 0 AND evidence IS NOT NULL AND
            CHAR_LENGTH(TRIM(evidence)) > 0
            )
        ),
    INDEX idx_memory_user_status_type (user_id, status, type),
    INDEX idx_memory_source_message (source_message_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
