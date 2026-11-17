package com.hzagent.domain.conversation;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Table("memory")
public record Memory(
        @Id Long id,
        Long userId,
        String type,
        String memoryKey,
        String content,
        Long sourceMessageId,
        String evidence,
        String status,
        Long version,

        @ReadOnlyProperty LocalDateTime createdAt,
        @ReadOnlyProperty LocalDateTime updatedAt,
        @ReadOnlyProperty String activeKey,
        @ReadOnlyProperty String activeEventFingerprint
) {
}