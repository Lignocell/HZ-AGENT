CREATE TABLE message
(
    id              BIGINT                                            NOT NULL AUTO_INCREMENT,
    conversation_id BIGINT                                            NOT NULL,
    request_id      CHAR(36) CHARACTER SET ascii COLLATE ascii_bin    NOT NULL, -- uuid，将问题和ai给的答案联系起来
    `sequence`      BIGINT                                            NOT NULL,
    role            VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    content         TEXT                                              NOT NULL,
    status          VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, -- 状态机
    model           VARCHAR(100) NULL,
    error_code      VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    created_at      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    completed_at    DATETIME(6) NULL,
-- 状态机：completed已完成，cancelled用户取消，failed发生错误，interrupted会话中断
    PRIMARY KEY (id),

    -- 消息必须属于真实存在的会话
    CONSTRAINT message_conversation FOREIGN KEY (conversation_id) REFERENCES conversation (id),

    -- 同一会话中，消息顺序号不能重复
    CONSTRAINT unique_message_conversation_sequence UNIQUE (conversation_id, `sequence`),

    -- 同一次请求最多保存一条用户消息和一条 AI 消息
    CONSTRAINT unique_message_conversation_request_role UNIQUE (conversation_id, request_id, role),

    CONSTRAINT check_message_sequence CHECK (`sequence` >= 1),

    CONSTRAINT check_message_role CHECK (role IN ('user', 'assistant')),

    -- 用户消息保存后已完成，AI 消息允许处于生成或结束状态
    CONSTRAINT check_message_status
        CHECK (
            (role = 'user' AND status = 'completed')
                OR
            (role = 'assistant' AND status IN ('generating', 'completed', 'cancelled', 'failed', 'interrupted'))
            )
) ENGINE=InnoDB
  DEFAULT CHARSET=utf8mb4
  COLLATE=utf8mb4_0900_ai_ci;