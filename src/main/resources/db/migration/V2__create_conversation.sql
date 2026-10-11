CREATE TABLE conversation
(
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    user_id       BIGINT       NOT NULL,
    title         VARCHAR(100) NOT NULL,
    next_sequence BIGINT       NOT NULL DEFAULT 1,
    created_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at    DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    deleted       BOOLEAN      NOT NULL DEFAULT FALSE,

    PRIMARY KEY (id),

    -- 会话必须关联真实存在的用户
    CONSTRAINT conversation_user FOREIGN KEY (user_id) REFERENCES `user` (id),

    -- 下一条消息的顺序号至少为 1
    CONSTRAINT check_conversation_next_sequence CHECK (next_sequence >= 1),

    -- 删除标记只能是 0 或 1
    CONSTRAINT check_conversation_deleted CHECK (deleted IN (0, 1)),

    -- 用于查询未删除的最近会话
    INDEX         idx_conversation_user_deleted_updated (user_id, deleted, updated_at, id)
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci;