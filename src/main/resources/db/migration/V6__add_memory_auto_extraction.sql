ALTER TABLE `user`
    ADD COLUMN memory_auto_extraction BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否允许后台自动抽取聊天记忆',
    ADD CONSTRAINT check_user_memory_auto_extraction CHECK (memory_auto_extraction IN (0, 1));