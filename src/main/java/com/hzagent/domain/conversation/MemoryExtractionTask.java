package com.hzagent.domain.conversation;

import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.ReadOnlyProperty;
import org.springframework.data.relational.core.mapping.Table;

import java.time.LocalDateTime;

@Table("memory_extraction_task")
public record MemoryExtractionTask(
        @Id Long id,
        Long userId,
        Long sourceMessageId,
        String status,
        Integer retryCount,
        Integer intervalTime,
        String errorCode,
        @ReadOnlyProperty LocalDateTime createdAt,
        @ReadOnlyProperty LocalDateTime updatedAt
) {
}